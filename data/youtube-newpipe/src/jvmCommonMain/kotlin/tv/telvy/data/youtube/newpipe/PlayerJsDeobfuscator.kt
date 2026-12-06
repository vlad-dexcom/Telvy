package tv.telvy.data.youtube.newpipe

import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.downloader.Downloader
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.common.UnavailableReason
import tv.telvy.data.youtube.api.CipheredUrl
import tv.telvy.data.youtube.api.DeobfuscatingPlayer
import tv.telvy.data.youtube.api.StreamDeobfuscator
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.TimeSource

/**
 * Telvy's own `n`/sig extractor (signed-in-streams §3.3). Fetches the current `tv-player-ias` player JS through the
 * source's cookie-less [downloader], turns it into a sandbox script ([PlayerJsPreprocessor]) and evaluates it once in
 * the Rhino sandbox ([PlayerJsRuntime]). Only URL strings and `s` values go in and only strings come out; it holds no
 * reference to the authenticated client, tokens or account (AC-3). Nothing is written to disk.
 *
 * Preparation is single-flight; at most one prepared player is kept and a new player id replaces it. All Rhino work
 * is serialized by one mutex on the IO dispatcher. Structural failures are remembered per player id for
 * `playerIdTtl`; fetch and heap failures are not (§3.3 "Failures").
 */
@Suppress("LongParameterList")
public class PlayerJsDeobfuscator internal constructor(
    private val downloader: Downloader,
    private val runtime: PlayerJsRuntime,
    private val streamChecker: StreamChecker,
    private val config: NewPipeConfig,
    private val dispatchers: DispatcherProvider,
    private val clock: Clock,
    private val heap: HeapProbe = RuntimeHeapProbe,
) : StreamDeobfuscator {
    private val prepareMutex = Mutex()
    private val jsMutex = Mutex()

    private var currentId: Pair<String, Instant>? = null
    private var prepared: Prepared? = null
    private var failure: RememberedFailure? = null

    override suspend fun player(): AppResult<DeobfuscatingPlayer> = prepareMutex.withLock {
        val now = clock.now()
        failure?.let { remembered ->
            if (now < remembered.at + config.playerIdTtl) return@withLock AppResult.Failure(remembered.error)
            failure = null
        }
        val id = currentId?.takeIf { now < it.second + config.playerIdTtl }?.first ?: when (val fetched = fetchId()) {
            is AppResult.Failure -> return@withLock fetched
            is AppResult.Success -> fetched.value.also { currentId = it to now }
        }
        prepared?.takeIf { it.playerId == id }?.let { return@withLock AppResult.Success(it) }
        // A new id replaces the old player; drop its scope before evaluating the next one.
        prepared = null
        prepare(id)
    }

    override suspend fun verify(url: String): AppResult<Unit> = streamChecker.check(url)

    // ---- preparation ---------------------------------------------------------------------------------------------

    @Suppress("ReturnCount")
    private suspend fun fetchId(): AppResult<String> {
        val body = when (val fetched = fetch(IFRAME_API_URL, "player js iframe_api: fetch")) {
            is AppResult.Failure -> return fetched
            is AppResult.Success -> fetched.value
        }
        val id = PlayerIdPattern.find(body)?.groupValues?.get(1)
            ?: return failed(AppError.Unavailable(UnavailableReason.Unsupported, "player js iframe_api: structure"))
        return AppResult.Success(id)
    }

    @Suppress("ReturnCount")
    private suspend fun prepare(id: String): AppResult<DeobfuscatingPlayer> {
        require(PlayerIdFormat.matches(id))
        if (!heap.hasHeadroom(config.playerJsHeapHeadroom)) return heapFailure(id)
        val started = TimeSource.Monotonic.markNow()
        return try {
            // The player source is only referenced inside fetchAndPreprocess, so it can be collected before evaluation.
            val script = when (val fetched = fetchAndPreprocess(id)) {
                is AppResult.Failure -> return fetched
                is AppResult.Success -> fetched.value
            }
            val preprocessedAt = started.elapsedNow()
            if (!heap.hasHeadroom(config.playerJsHeapHeadroom)) return heapFailure(id)
            val usedBefore = heap.used()
            val player = evaluate(id, script)
            prepared = player
            Log.i(TAG) {
                "Player JS $id prepared in ${started.elapsedNow().inWholeMilliseconds} ms (fetch+preprocess " +
                    "${preprocessedAt.inWholeMilliseconds} ms, compile ${player.compileMillis} ms, execute " +
                    "${player.execMillis} ms); ${script.statements} statements, " +
                    "${script.dropped} dropped, ${script.solverCount} solvers; heap used ${usedBefore / MIB} → " +
                    "${heap.used() / MIB} MiB of ${heap.max() / MIB} MiB"
            }
            AppResult.Success(player)
        } catch (e: PlayerJsException) {
            val error = e.toAppError()
            if (e.failure in RememberedKinds) failure = RememberedFailure(error, clock.now())
            failed(error)
        } catch (e: ScriptTimeoutError) {
            failed(ErrorMapper.map(e))
        }
    }

    /**
     * The player JS, capped at `maxPlayerJsBytes` (the downloader of the factory aborts there; the length is checked
     * again for any other downloader). Too large: [PlayerJsFailure.Size], remembered like a structural failure.
     */
    private suspend fun fetchAndPreprocess(id: String): AppResult<PreparedPlayerScript> {
        val fetched = try {
            fetch(playerJsUrl(id), "player js $id: fetch", rethrowTooLarge = true)
        } catch (@Suppress("SwallowedException") e: ResponseTooLargeException) {
            throw PlayerJsException(PlayerJsFailure.Size, id)
        }
        return when (fetched) {
            is AppResult.Failure -> fetched
            is AppResult.Success -> {
                // UTF-16 length ≤ UTF-8 byte length, so this never rejects a body the byte cap let through.
                if (fetched.value.length > config.maxPlayerJsBytes) throw PlayerJsException(PlayerJsFailure.Size, id)
                AppResult.Success(withContext(dispatchers.io) { PlayerJsPreprocessor.preprocess(fetched.value, id) })
            }
        }
    }

    private suspend fun evaluate(id: String, script: PreparedPlayerScript): Prepared = jsMutex.withLock {
        withContext(dispatchers.io) {
            val scope = runtime.evaluate(script.script, id)
            Prepared(id, script.signatureTimestamp, scope).also { selfCheck(it) }
        }
    }

    private fun heapFailure(id: String): AppResult.Failure =
        failed(PlayerJsException(PlayerJsFailure.Heap, id).toAppError())

    private fun failed(error: AppError): AppResult.Failure {
        Log.w(TAG) { "Player JS failed: ${error::class.simpleName}: ${error.message}" }
        return AppResult.Failure(error)
    }

    /** GET [url] through the downloader; non-200 → `Http(status, [statusMessage])`, exceptions as ErrorMapper maps. */
    private suspend fun fetch(
        url: String,
        statusMessage: String,
        rethrowTooLarge: Boolean = false,
    ): AppResult<String> = try {
        val response = runInterruptible(dispatchers.io) { downloader.get(url) }
        if (response.responseCode() == HTTP_OK) {
            AppResult.Success(response.responseBody())
        } else {
            failed(AppError.Http(response.responseCode(), statusMessage))
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: ResponseTooLargeException) {
        if (rethrowTooLarge) throw e
        failed(ErrorMapper.map(e))
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        failed(ErrorMapper.map(e))
    }

    /** §3.3 step 5: a fixed sample `n` and `s` must solve, match the output rules and change. */
    private fun selfCheck(player: Prepared) {
        val output = runtime.session { solver -> player.solveOne(solver, SAMPLE_SIG, SAMPLE_N) }
        val ok = output != null && output.first != SAMPLE_SIG && output.second != SAMPLE_N
        if (!ok) throw PlayerJsException(PlayerJsFailure.SelfCheck, player.playerId)
    }

    // ---- prepared player -----------------------------------------------------------------------------------------

    private inner class Prepared(
        override val playerId: String,
        override val signatureTimestamp: Int,
        private val scope: PlayerScope,
    ) : DeobfuscatingPlayer {
        val compileMillis: Long get() = scope.compileMillis
        val execMillis: Long get() = scope.execMillis

        override suspend fun deobfuscate(urls: List<CipheredUrl>): AppResult<List<String>> = try {
            val result = jsMutex.withLock {
                withContext(dispatchers.io) {
                    runtime.session { solver ->
                        val batch = Batch(solver)
                        urls.map { rewrite(batch, it) }
                    }
                }
            }
            AppResult.Success(result)
        } catch (e: PlayerJsException) {
            failed(e.toAppError())
        } catch (e: ScriptTimeoutError) {
            failed(ErrorMapper.map(e))
        }

        /** One `deobfuscate` call: the `n` and `s` values of a response repeat across formats, solve each once. */
        private inner class Batch(val solver: PlayerJsRuntime.Solver) {
            val n = HashMap<String, String>()
            val sig = HashMap<String, String>()
        }

        private fun rewrite(batch: Batch, entry: CipheredUrl): String {
            val queryStart = entry.url.indexOf('?')
            val base = if (queryStart < 0) entry.url else entry.url.substring(0, queryStart)
            val params = if (queryStart < 0) {
                mutableListOf()
            } else {
                entry.url.substring(queryStart + 1).split('&').toMutableList()
            }
            val nIndex = params.indexOfFirst { it.startsWith("n=") }
            val n = if (nIndex >= 0) URLDecoder.decode(params[nIndex].substring(2), "UTF-8") else null
            val sig = entry.s
            val sp = entry.sp?.takeIf { it.isNotEmpty() } ?: DEFAULT_SP
            if (sig != null && !SpFormat.matches(sp)) throw PlayerJsException(PlayerJsFailure.InvalidOutput, playerId)
            val solvedN = n?.let { value ->
                batch.n.getOrPut(value) { solve(batch.solver, null, value).second }
            }
            val solvedSig = sig?.let { value ->
                batch.sig.getOrPut(value) { solve(batch.solver, value, SAMPLE_N).first }
            }
            if (nIndex >= 0 && solvedN != null) params[nIndex] = "n=" + encode(solvedN)
            if (solvedSig != null) {
                params.removeAll { it.startsWith("$sp=") }
                params += "$sp=" + encode(solvedSig)
            }
            return if (params.isEmpty()) base else base + "?" + params.joinToString("&")
        }

        /** Solves through every candidate; outputs as (sig, n). Throws Solve/InvalidOutput. */
        private fun solve(solver: PlayerJsRuntime.Solver, sig: String?, n: String): Pair<String, String> {
            val outputs = scope.solvers.mapNotNull { solver.call(scope, it, sig, n) }
            if (outputs.isEmpty()) throw PlayerJsException(PlayerJsFailure.Solve, playerId)
            val validated = outputs.map { validate(it, sig != null) }
            if (validated.distinct().size != 1) throw PlayerJsException(PlayerJsFailure.Solve, playerId)
            return validated.first()
        }

        /** Like [solve] for the self-check: null instead of throwing. */
        fun solveOne(solver: PlayerJsRuntime.Solver, sig: String, n: String): Pair<String, String>? = try {
            solve(solver, sig, n)
        } catch (@Suppress("SwallowedException") e: PlayerJsException) {
            null
        }

        private fun validate(output: SolverOutput, withSig: Boolean): Pair<String, String> {
            val n = output.n as? CharSequence
            val s = output.s as? CharSequence
            val validN = n != null && NFormat.matches(n)
            val validS = !withSig || (s != null && SigFormat.matches(s))
            if (!validN || !validS) throw PlayerJsException(PlayerJsFailure.InvalidOutput, playerId)
            return (if (withSig) s.toString() else "") to n.toString()
        }

        override fun toString(): String = "DeobfuscatingPlayer($playerId)"
    }

    private class RememberedFailure(val error: AppError, val at: Instant)

    internal companion object {
        private const val TAG = "PlayerJs"
        const val IFRAME_API_URL = "https://www.youtube.com/iframe_api"
        private const val HTTP_OK = 200
        private const val DEFAULT_SP = "signature"
        private const val MIB = 1024 * 1024

        /** Fixed self-check inputs (made up for Telvy; only their alphabet and length matter). */
        const val SAMPLE_N = "Tq7vXz2LmK9pRs4W"
        const val SAMPLE_SIG = "AOq0QJ8wRgIhAKr7Fz2mXp1LcV9bN4tYw6QeU3sHj8dGk5oPi0ZaRlMnAiEAx2Cv7Bn9Mq4Lw8" +
            "Ks1Jd5Hf3Gt6Ry0UeWi2Oo4Pa7Sz9Xc"

        private val PlayerIdPattern = Regex("""player\\?/([0-9a-f]{8})\\?/""")
        private val PlayerIdFormat = Regex("[0-9a-f]{8}")
        private val NFormat = Regex("[A-Za-z0-9_-]{1,128}")
        private val SigFormat = Regex("[A-Za-z0-9_=.-]{1,512}")
        private val SpFormat = Regex("[A-Za-z0-9_]{1,32}")
        private val RememberedKinds = setOf(
            PlayerJsFailure.Size,
            PlayerJsFailure.Structure,
            PlayerJsFailure.NoSolver,
            PlayerJsFailure.Evaluation,
            PlayerJsFailure.SelfCheck,
        )

        fun playerJsUrl(id: String): String =
            "https://www.youtube.com/s/player/$id/tv-player-ias.vflset/tv-player-ias.js"

        private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
    }
}

internal fun PlayerJsException.toAppError(): AppError =
    AppError.Unavailable(UnavailableReason.Unsupported, message.orEmpty())

/** Free-heap probe for the evaluation's transient peak (signed-in-streams §3.3 "Budgets"). */
internal interface HeapProbe {
    fun used(): Long

    fun max(): Long

    /** At least [bytes] can still be allocated; may run one GC before giving up. */
    fun hasHeadroom(bytes: Long): Boolean
}

internal object RuntimeHeapProbe : HeapProbe {
    override fun used(): Long = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }

    override fun max(): Long = Runtime.getRuntime().maxMemory()

    override fun hasHeadroom(bytes: Long): Boolean {
        if (max() - used() >= bytes) return true
        // Rare (once per player version): collect garbage before reporting Unsupported.
        @Suppress("ExplicitGarbageCollectionCall")
        System.gc()
        return max() - used() >= bytes
    }
}
