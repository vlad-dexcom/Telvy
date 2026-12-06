package tv.telvy.data.youtube.newpipe

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import tv.telvy.core.common.AppError
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.testing.FakeClock
import tv.telvy.data.youtube.api.CipheredUrl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * signed-in-streams AC-3 (deobfuscator part), AC-4, AC-16, AC-17, AC-19: [PlayerJsDeobfuscator] on Telvy's synthetic
 * players (written from scratch for these tests, see `resources/playerjs/`).
 */
@Suppress("TooManyFunctions")
class PlayerJsDeobfuscatorTest : LogCheckingTest() {
    private val clock = FakeClock()
    private val iframe = PlayerJsDeobfuscator.IFRAME_API_URL
    private fun js(id: String = ID) = PlayerJsDeobfuscator.playerJsUrl(id)

    private fun deobfuscator(downloader: MapDownloader, heap: HeapProbe = RuntimeHeapProbe) =
        PlayerJsTesting.deobfuscator(downloader, clock = clock, heap = heap)

    private fun downloader(name: String) =
        PlayerJsTesting.downloaderFor(ID, mapOf(ID to PlayerJsTesting.synthetic(name)))

    private suspend fun failureOf(name: String, vararg urls: CipheredUrl): AppError {
        val player = deobfuscator(downloader(name)).player()
        if (urls.isEmpty()) return player.failure()
        return player.success().deobfuscate(urls.toList()).failure()
    }

    private fun unsupported(kind: String) = AppError.Unavailable(UnavailableReason.Unsupported, "player js $ID: $kind")

    // ---- AC-17: one test per §3.3 table row --------------------------------------------------------------------

    @Test
    fun ac17FetchFailuresMapLikeTheDownloaderAndAreRetried() = runTest {
        val downloader = downloader("direct").apply { fail(js()) }
        val deobfuscator = deobfuscator(downloader)
        assertIs<AppError.Network>(deobfuscator.player().failure())
        assertIs<AppError.Network>(deobfuscator.player().failure())
        assertEquals(2, downloader.count(js()), "a fetch failure isn't remembered")
        downloader.fail(iframe) { ReCaptchaException("captcha", iframe) }
        clock.advanceBy(2.hours())
        assertEquals(UnavailableReason.BotCheck, (deobfuscator.player().failure() as AppError.Unavailable).reason)
    }

    @Test
    fun ac17FetchStatusIsHttpAndRetried() = runTest {
        val downloader = downloader("direct").apply { respond(js(), "", status = 503) }
        val deobfuscator = deobfuscator(downloader)
        assertEquals(AppError.Http(503, "player js $ID: fetch"), deobfuscator.player().failure())
        downloader.respond(js(), PlayerJsTesting.synthetic("direct"))
        assertEquals(ID, deobfuscator.player().success().playerId)
        downloader.respond(iframe, "", status = 500)
        clock.advanceBy(2.hours())
        assertEquals(AppError.Http(500, "player js iframe_api: fetch"), deobfuscator.player().failure())
    }

    @Test
    fun ac17StructureNoSolverEvaluationAndSelfCheck() = runTest {
        assertEquals(unsupported("structure"), failureOf("no-wrapper"))
        assertEquals(unsupported("structure"), failureOf("bad-sts"))
        assertEquals(unsupported("no solver"), failureOf("no-solver"))
        assertEquals(unsupported("self-check"), failureOf("selfcheck-identity"))
        val throwing = PlayerJsTesting.synthetic("direct").replace("var tbl=", "var broken=undefined.x;var tbl=")
        val downloader = PlayerJsTesting.downloaderFor(ID, mapOf(ID to throwing))
        assertEquals(unsupported("evaluation"), deobfuscator(downloader).player().failure())
    }

    @Test
    fun ac17DisagreeingCandidatesAreSolveAndBadOutputsAreInvalidOutput() = runTest {
        // Both candidates agree on the self-check sample, so preparation succeeds.
        assertEquals(unsupported("solve"), failureOf("disagree", CipheredUrl("$BASE?n=Zabc", null, null)))
        assertEquals(unsupported("output"), failureOf("bad-output", CipheredUrl("$BASE?n=Zabc", null, null)))
        // AC-16: a number is not a JS string.
        assertEquals(unsupported("output"), failureOf("bad-output", CipheredUrl("$BASE?n=Yabc", null, null)))
        assertEquals(unsupported("output"), failureOf("direct", CipheredUrl(BASE, "abc", "bad name")))
        val tooLong = "a".repeat(200)
        assertEquals(unsupported("output"), failureOf("direct", CipheredUrl("$BASE?n=$tooLong", null, null)))
    }

    @Test
    fun ac16NonTerminatingPlayerIsAbortedAsSecurity() = runTest {
        val started = TimeSource.Monotonic.markNow()
        assertIs<AppError.Security>(failureOf("endless"))
        assertTrue(started.elapsedNow() < FixtureSupport.defaultConfig.scriptTimeout + 1.seconds)
    }

    @Test
    fun ac16JavaAndNetworkObjectsAreUnreachable() = runTest {
        listOf(
            "java.lang.System.exit(1)",
            "Packages.java.io.File",
            "''.getClass()",
            "new Packages.java.lang.Object()",
            "fetch('https://example.com')",
            "new XMLHttpRequest()",
        ).forEach { escape ->
            val js = PlayerJsTesting.synthetic("direct").replace("var tbl=", "var probe=$escape;var tbl=")
            val downloader = PlayerJsTesting.downloaderFor(ID, mapOf(ID to js))
            assertEquals(unsupported("evaluation"), deobfuscator(downloader).player().failure(), escape)
        }
        val probe = PlayerJsTesting.synthetic("direct").replace(
            "var tbl=",
            "_telvy.probe=[typeof fetch,typeof XMLHttpRequest.prototype.open,typeof java,typeof Packages].join();" +
                "var tbl=",
        )
        val script = PlayerJsPreprocessor.preprocess(probe, ID).script
        val scope = PlayerJsRuntime(PlayerJsTesting.rhino()).evaluate(script, ID).scope
        val telvy = scope.get("_telvy", scope) as org.mozilla.javascript.Scriptable
        assertEquals("undefined,undefined,undefined,undefined", telvy.get("probe", telvy).toString())
    }

    // ---- AC-19: caching ----------------------------------------------------------------------------------------

    @Test
    fun ac19ConcurrentCallersPrepareOnceAndTheIdIsCachedForItsTtl() = runBlocking {
        val downloader = downloader("direct")
        val deobfuscator = deobfuscator(downloader)
        val players = (1..5).map { async { deobfuscator.player() } }.awaitAll().map { it.success() }
        players.forEach { assertSame(players.first(), it) }
        assertEquals(1, downloader.count(iframe))
        assertEquals(1, downloader.count(js()))
        clock.advanceBy(59.minutes)
        assertSame(players.first(), deobfuscator.player().success())
        assertEquals(1, downloader.count(iframe))
        clock.advanceBy(1.minutes)
        assertSame(players.first(), deobfuscator.player().success(), "same id: the prepared player is reused")
        assertEquals(2, downloader.count(iframe))
        assertEquals(1, downloader.count(js()))
    }

    @Test
    fun ac19ANewPlayerIdReplacesThePreparedPlayer() = runTest {
        val downloader = downloader("direct")
        val deobfuscator = deobfuscator(downloader)
        val first = deobfuscator.player().success()
        downloader.respond(iframe, PlayerJsTesting.iframeApi(OTHER))
        downloader.respond(js(OTHER), PlayerJsTesting.synthetic("pooled"))
        clock.advanceBy(2.hours())
        val second = deobfuscator.player().success()
        assertNotSame(first, second)
        assertEquals(OTHER, second.playerId)
        assertEquals(1, downloader.count(js(OTHER)))
    }

    @Test
    fun ac19StructuralFailuresAreRememberedUntilTheTtlEnds() = runBlocking {
        listOf("no-wrapper", "no-solver", "selfcheck-identity").forEach { name ->
            val downloader = downloader(name)
            val deobfuscator = deobfuscator(downloader)
            val failures = (1..4).map { async { deobfuscator.player() } }.awaitAll().map { it.failure() }
            assertEquals(1, failures.distinct().size)
            clock.advanceBy(30.minutes)
            assertEquals(failures.first(), deobfuscator.player().failure())
            assertEquals(1, downloader.count(iframe), name)
            assertEquals(1, downloader.count(js()), name)
            clock.advanceBy(31.minutes)
            deobfuscator.player()
            assertEquals(2, downloader.count(js()), "$name: retried after playerIdTtl")
        }
    }

    /** Review of #126: a dedicated player JS cap (default 6 MiB) bounds Rhino's compile time and heap. */
    @Test
    fun playerJsAboveTheSizeCapIsUnsupportedAndRemembered() = runTest {
        assertEquals(6L * 1024 * 1024, FixtureSupport.defaultConfig.maxPlayerJsBytes)
        val js = PlayerJsTesting.synthetic("direct")
        val config = FixtureSupport.defaultConfig.copy(maxPlayerJsBytes = js.length - 1L)
        val downloader = downloader("direct")
        val deobfuscator = PlayerJsTesting.deobfuscator(downloader, config = config, clock = clock)
        assertEquals(unsupported("size"), deobfuscator.player().failure())
        assertEquals(unsupported("size"), deobfuscator.player().failure())
        assertEquals(1, downloader.count(js()), "remembered: no download loop")
        // The factory's capped downloader aborts the read itself.
        val aborting = downloader("direct").apply { fail(js()) { ResponseTooLargeException(config.maxPlayerJsBytes) } }
        assertEquals(unsupported("size"), PlayerJsTesting.deobfuscator(aborting, config = config).player().failure())
        // At the cap it prepares.
        val exact = FixtureSupport.defaultConfig.copy(maxPlayerJsBytes = js.length.toLong())
        assertEquals(ID, PlayerJsTesting.deobfuscator(downloader("direct"), config = exact).player().success().playerId)
    }

    @Test
    fun heapHeadroomBelowTheBudgetIsUnsupportedWithoutDownloadingThePlayer() = runTest {
        val downloader = downloader("direct")
        var free = false
        val heap = object : HeapProbe {
            override fun used() = 0L
            override fun max() = 0L
            override fun hasHeadroom(bytes: Long): Boolean {
                assertEquals(FixtureSupport.defaultConfig.playerJsHeapHeadroom, bytes)
                return free
            }
        }
        val deobfuscator = deobfuscator(downloader, heap)
        assertEquals(unsupported("heap"), deobfuscator.player().failure())
        assertEquals(0, downloader.count(js()))
        free = true
        assertEquals(ID, deobfuscator.player().success().playerId, "a heap failure isn't remembered")
    }

    // ---- deobfuscate, AC-3, AC-4 -------------------------------------------------------------------------------

    @Test
    fun deobfuscateKeepsOrderAppliesSpAndLeavesUrlsWithoutNAlone() = runTest {
        val player = deobfuscator(downloader("direct")).player().success()
        val urls = player.deobfuscate(
            listOf(
                CipheredUrl("$BASE?itag=1&n=abcDEF123_-xyz", null, null),
                CipheredUrl("$BASE?itag=2", SIG_IN, null),
                CipheredUrl("$BASE?itag=3&n=abcDEF123_-xyz&lsig=x", SIG_IN, "sig"),
            ),
        ).success()
        assertEquals(
            listOf(
                "$BASE?itag=1&n=yx-_321FEDcbazs",
                "$BASE?itag=2&signature=9-_%3D.x876543210JIHGFEDC",
                "$BASE?itag=3&n=yx-_321FEDcbazs&lsig=x&sig=9-_%3D.x876543210JIHGFEDC",
            ),
            urls,
        )
    }

    @Test
    fun ac3Ac4NoCredentialsSentAndNoValuesInMessagesOrLogs() = runTest {
        val secrets = listOf("Zsecretn", "Ysecretn", "SECRETSIG0123456789")
        val downloader = downloader("direct")
        val player = deobfuscator(downloader).player().success()
        player.deobfuscate(listOf(CipheredUrl("$BASE?n=${secrets[0]}", secrets[2], null))).success()
        val errors = listOf(
            failureOf("disagree", CipheredUrl("$BASE?n=${secrets[0]}", secrets[2], null)),
            failureOf("bad-output", CipheredUrl("$BASE?n=${secrets[1]}", secrets[2], null)),
            failureOf("no-wrapper"),
            failureOf("endless"),
        )
        downloader.requests.forEach { request ->
            val names = request.headers().keys.map { it.lowercase() }
            assertFalse("authorization" in names || "cookie" in names)
        }
        (errors.map { it.message } + logs.entries.map { it.message }).forEach { text ->
            secrets.forEach { assertFalse(it in text, "'$it' in '$text'") }
            assertFalse("yx-_321" in text)
        }
        assertEquals("CipheredUrl([REDACTED])", CipheredUrl(BASE, secrets[2], null).toString())
    }

    private fun Int.hours() = (this * 60).minutes

    private companion object {
        const val ID = "0123abcd"
        const val OTHER = "4567cdef"
        const val BASE = "https://rr1---sn-test.googlevideo.com/videoplayback"
        const val SIG_IN = "ABCDEFGHIJ0123456789.=_-x"
    }
}
