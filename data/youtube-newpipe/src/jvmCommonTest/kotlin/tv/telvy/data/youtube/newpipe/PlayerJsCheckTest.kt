// Developer-only task against real YouTube; no DispatcherProvider to inject here.
@file:Suppress("InjectDispatcher")

package tv.telvy.data.youtube.newpipe

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume
import tv.telvy.core.common.AppResult
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.data.youtube.api.CipheredUrl
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.TimeSource

/**
 * AC-18 (manual, network): `./gradlew :data:youtube-newpipe:playerJsCheck` (never part of `check`/`prePr`).
 *
 * For each player pinned in `playerjs/player-fixtures.json`: downloads its `tv-player-ias` JS into
 * `build/playerjs/` (Google's code is never committed, decision Q6), verifies its SHA-256, and asserts the recorded
 * `n`/sig vectors through the public [PlayerJsDeobfuscator] path. Then prepares the live `iframe_api` player and runs
 * its self-check. `-Ptelvy.playerJsDir=<dir>` reads `<id>.js` files from a local directory instead of downloading.
 */
class PlayerJsCheckTest {
    private val enabled = System.getProperty("telvy.playerJsCheck") == "true"
    private val cacheDir = File(System.getProperty("telvy.playerJsCache") ?: "build/playerjs")
    private val localDir = System.getProperty("telvy.playerJsDir")?.takeIf { it.isNotBlank() }?.let(::File)

    private class PinnedPlayer(
        val id: String,
        val variant: String,
        val sha256: String,
        val signatureTimestamp: Int,
        val n: List<Pair<String, String>>,
        val sig: List<Pair<String, String>>,
    )

    private fun pinnedPlayers(): List<PinnedPlayer> {
        fun vectors(o: JsonObject, key: String) = o.getValue(key).jsonArray.map {
            val vector = it.jsonObject
            vector.getValue("input").jsonPrimitive.content to vector.getValue("expected").jsonPrimitive.content
        }
        val root = Json.parseToJsonElement(PlayerJsTesting.resource("player-fixtures.json")).jsonObject
        return root.getValue("players").jsonArray.map { element ->
            val o = element.jsonObject
            PinnedPlayer(
                id = o.getValue("id").jsonPrimitive.content,
                variant = o.getValue("variant").jsonPrimitive.content,
                sha256 = o.getValue("sha256").jsonPrimitive.content,
                signatureTimestamp = o.getValue("signatureTimestamp").jsonPrimitive.int,
                n = vectors(o, "n"),
                sig = vectors(o, "sig"),
            )
        }
    }

    private val network by lazy {
        KtorDownloader(createHttpClient(NetworkConfig(userAgent = "Telvy/check")), MAX_BYTES)
    }

    @Test
    fun ac18RecordedPlayersSolveTheirVectors() = runBlocking {
        Assume.assumeTrue("playerJsCheck only", enabled)
        val players = pinnedPlayers()
        assertTrue(players.size >= MIN_PLAYERS, "at least 05692067 and the 8 players of sts 20777–20790")
        players.forEach { pinned ->
            assertEquals("tv-player-ias", pinned.variant)
            val js = playerJs(pinned)
            assertEquals(pinned.sha256, sha256(js), "${pinned.id}: SHA-256 of the pinned player")
            val started = TimeSource.Monotonic.markNow()
            val downloader = PlayerJsTesting.downloaderFor(pinned.id, mapOf(pinned.id to js))
            val deobfuscator = PlayerJsTesting.deobfuscator(downloader)
            val player = deobfuscator.player().successOrFail(pinned.id)
            val prepared = started.elapsedNow()
            assertEquals(pinned.signatureTimestamp, player.signatureTimestamp, "${pinned.id}: signatureTimestamp")
            pinned.n.forEach { (input, expected) ->
                val url = player.deobfuscate(listOf(CipheredUrl("$BASE&n=$input", null, null)))
                    .successOrFail(pinned.id).single()
                assertEquals("n=$expected", url.split('&').single { it.startsWith("n=") }, "${pinned.id}: n")
            }
            pinned.sig.forEach { (input, expected) ->
                val url = player.deobfuscate(listOf(CipheredUrl(BASE, input, "sig")))
                    .successOrFail(pinned.id).single()
                val sig = java.net.URLDecoder.decode(url.substringAfter("&sig="), Charsets.UTF_8)
                assertEquals(expected, sig, "${pinned.id}: sig")
            }
            val script = PlayerJsPreprocessor.preprocess(js, pinned.id)
            println(
                "playerJsCheck ${pinned.id} sts=${pinned.signatureTimestamp}: OK " +
                    "(prepared in ${prepared.inWholeMilliseconds} ms; ${script.statements} statements, " +
                    "${script.dropped} dropped, ${script.solverCount} candidates)",
            )
        }
    }

    @Test
    fun ac18LivePlayerPassesItsSelfCheck() = runBlocking {
        Assume.assumeTrue("playerJsCheck only", enabled)
        val started = TimeSource.Monotonic.markNow()
        val deobfuscator = PlayerJsTesting.deobfuscator(network, clock = Clock.System)
        val player = deobfuscator.player().successOrFail("live")
        println(
            "playerJsCheck live ${player.playerId} sts=${player.signatureTimestamp}: OK " +
                "(fetched and prepared in ${started.elapsedNow().inWholeMilliseconds} ms)",
        )
    }

    @Suppress("ReturnCount")
    private fun playerJs(pinned: PinnedPlayer): String {
        localDir?.let { dir -> return File(dir, "${pinned.id}.js").readText() }
        val cached = File(cacheDir, "${pinned.id}-${pinned.variant}.js")
        if (cached.isFile && sha256(cached.readText()) == pinned.sha256) return cached.readText()
        val response = network.get(PlayerJsDeobfuscator.playerJsUrl(pinned.id))
        assertEquals(200, response.responseCode(), "${pinned.id}: download")
        cacheDir.mkdirs()
        cached.writeText(response.responseBody())
        return response.responseBody()
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun <T> AppResult<T>.successOrFail(id: String): T = when (this) {
        is AppResult.Success -> value
        is AppResult.Failure -> throw AssertionError("$id: ${error::class.simpleName}: ${error.message}")
    }

    private companion object {
        const val MIN_PLAYERS = 9
        const val MAX_BYTES = 16L * 1024 * 1024
        const val BASE = "https://rr1---sn-check.googlevideo.com/videoplayback?expire=1&itag=18"
    }
}
