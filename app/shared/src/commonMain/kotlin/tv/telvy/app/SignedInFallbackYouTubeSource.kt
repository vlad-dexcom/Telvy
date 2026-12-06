package tv.telvy.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.model.StreamInfo
import tv.telvy.core.model.VideoId
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.youtube.api.AgeGatedPlayback
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.StreamDeobfuscator
import tv.telvy.data.youtube.api.VideoDetails
import tv.telvy.data.youtube.api.YouTubeSource
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

/**
 * The app's [YouTubeSource] (signed-in-streams §3.6): [anonymous] for everything, and for `videoDetails`/`streams` of
 * a video the anonymous source reports as `Unavailable(AgeRestricted)`, the active account's
 * [AuthenticatedYouTube.ageGatedPlayback] with [deobfuscator]. Guests get `Unavailable(AgeRestrictedSignedOut)` and
 * no authenticated request.
 *
 * [auth], [authenticated] and [deobfuscator] are resolved only on that path (app-shells AC-11: Koin start and
 * non-age-gated videos create none of them). One fallback runs per (account, video) at a time and its result is
 * shared by concurrent callers and cached in memory until its streams expire (max [CACHE_SIZE], LRU). Entries are
 * keyed by account and dropped when the active account changes (AC-7). An id known to be age-gated skips the
 * anonymous call later in the session (AC-5).
 */
@Suppress("TooManyFunctions", "LongParameterList") // the YouTubeSource methods; lazy dependencies
internal class SignedInFallbackYouTubeSource(
    private val anonymous: YouTubeSource,
    private val authenticated: suspend () -> AuthenticatedYouTube,
    private val deobfuscator: suspend () -> StreamDeobfuscator,
    private val auth: suspend () -> AuthRepository,
    private val clock: Clock,
    private val scope: CoroutineScope,
) : YouTubeSource by anonymous {
    private data class Key(val accountId: String, val video: VideoId)

    private val mutex = Mutex()
    private val cache = LinkedHashMap<Key, AgeGatedPlayback>(CACHE_SIZE, LOAD_FACTOR, true)
    private val inFlight = HashMap<Key, Deferred<AppResult<AgeGatedPlayback>>>()

    /** Ids the anonymous source reported as age-restricted, with its message. */
    private val ageGated = LinkedHashMap<VideoId, String>(CACHE_SIZE, LOAD_FACTOR, true)
    private var cacheAccount: String? = null

    override suspend fun videoDetails(id: VideoId): AppResult<VideoDetails> =
        resolve(id, refresh = false, call = { anonymous.videoDetails(id) }) { it.details }

    override suspend fun streams(id: VideoId, refresh: Boolean): AppResult<StreamInfo> =
        resolve(id, refresh, call = { anonymous.streams(id, refresh) }) { it.streams }

    @Suppress("ReturnCount")
    private suspend fun <T> resolve(
        id: VideoId,
        refresh: Boolean,
        call: suspend () -> AppResult<T>,
        pick: (AgeGatedPlayback) -> T,
    ): AppResult<T> {
        val message = knownAgeGated(id) ?: run {
            val result = call()
            val error = ((result as? AppResult.Failure)?.error as? AppError.Unavailable)
                ?.takeIf { it.reason == UnavailableReason.AgeRestricted }
                ?: return result
            mutex.withLock {
                ageGated[id] = error.message
                trim(ageGated)
            }
            error.message
        }
        val accountId = auth().activeAccount.value?.id
        if (accountId == null) {
            mutex.withLock {
                cache.clear()
                cacheAccount = null
            }
            return AppResult.Failure(AppError.Unavailable(UnavailableReason.AgeRestrictedSignedOut, message))
        }
        return when (val playback = fallback(Key(accountId, id), refresh)) {
            is AppResult.Success -> AppResult.Success(pick(playback.value))
            is AppResult.Failure -> playback
        }
    }

    private suspend fun knownAgeGated(id: VideoId): String? = mutex.withLock { ageGated[id] }

    private suspend fun fallback(key: Key, refresh: Boolean): AppResult<AgeGatedPlayback> {
        val pending = mutex.withLock {
            if (cacheAccount != key.accountId) {
                cache.clear()
                cacheAccount = key.accountId
            }
            if (refresh) cache.remove(key)
            cache[key]?.takeIf { isFresh(it) }?.let { return AppResult.Success(it) }
            // A finished entry stays behind when all its callers were cancelled; never hand it out later.
            inFlight[key]?.takeIf { it.isActive }
                ?: scope.async { resolveOnce(key) }.also { inFlight[key] = it }
        }
        val result = pending.await()
        mutex.withLock {
            if (inFlight[key] === pending) inFlight.remove(key)
            if (result is AppResult.Success && result.value.accountId == key.accountId &&
                cacheAccount == key.accountId
            ) {
                cache[key] = result.value
                trim(cache)
            }
        }
        return result
    }

    private suspend fun resolveOnce(key: Key): AppResult<AgeGatedPlayback> {
        val result = try {
            authenticated().ageGatedPlayback(key.video, deobfuscator())
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            // A lazy dependency (InnerTube, the NewPipe source) could not be created; the contract never throws.
            AppResult.Failure(AppError.Unknown("age-gated fallback unavailable", e))
        }
        return when {
            result is AppResult.Success && result.value.accountId != key.accountId ->
                AppResult.Failure(AppError.Unavailable(UnavailableReason.AgeRestricted, "age-gated: account changed"))
            result is AppResult.Failure -> AppResult.Failure(neverNotFound(result.error)).also { logFailure(it.error) }
            else -> result
        }
    }

    private fun isFresh(playback: AgeGatedPlayback): Boolean =
        clock.now() < (playback.streams.expiresAt ?: return false) - EXPIRY_MARGIN

    /** §3.6 step 6: a video the anonymous source found is never reported as not found. */
    private fun neverNotFound(error: AppError): AppError =
        if (error is AppError.Unavailable && error.reason == UnavailableReason.NotFound) {
            AppError.Unavailable(UnavailableReason.AgeRestricted, error.message)
        } else {
            error
        }

    /** One line per failure: class, reason and the (secret-free, AppError contract) message, e.g. the §3.3 kind. */
    private fun logFailure(error: AppError) {
        val reason = (error as? AppError.Unavailable)?.reason?.let { "($it)" }.orEmpty()
        Log.w(TAG) { "Age-gated fallback failed: ${error::class.simpleName}$reason: ${error.message}" }
    }

    private fun <K, V> trim(map: LinkedHashMap<K, V>) {
        while (map.size > CACHE_SIZE) map.remove(map.keys.first())
    }

    private companion object {
        const val TAG = "YouTube"
        const val CACHE_SIZE = 32
        const val LOAD_FACTOR = 0.75f

        /** Don't hand out URLs that expire before the player is likely done loading them. */
        val EXPIRY_MARGIN = 1.minutes
    }
}
