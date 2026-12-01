@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.data.youtube.innertube

import io.ktor.http.HttpHeaders
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.common.UnavailableReason
import tv.telvy.data.youtube.api.WatchSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@Suppress("TooManyFunctions")
class WatchSessionTest {
    private suspend fun InnerTubeEnv.start(config: InnerTubeConfig = InnerTubeEnv.Config): WatchSession {
        load("player")
        return youtube(config).startWatchSession(Synthetic.video(1)).success()
    }

    private fun playerWith(url: String): String =
        """{"playabilityStatus":{"status":"OK"},"playbackTracking":{"videostatsPlaybackUrl":{"baseUrl":"$url"},""" +
            """"videostatsWatchtimeUrl":{"baseUrl":"$url"}}}"""

    @Test
    fun ac8TrackingUrlsOutsideTheNarrowAllowListAreRejected() = envTest {
        signIn("a")
        val youtube = youtube()
        val rejected = listOf(
            "http://s.youtube.com/api/stats/playback",
            "https://youtube.com.evil.com/api/stats/playback",
            "https://studio.youtube.com/api/stats/playback",
            "https://youtubei.googleapis.com/api/stats/playback",
            "https://s.youtube.com:8443/api/stats/playback",
            "https://user@s.youtube.com/api/stats/playback",
            "https://user:pw@s.youtube.com/api/stats/playback",
        )
        rejected.forEach { url ->
            script = { if (it.endpoint == "player") Reply.Json(200, playerWith(url)) else null }
            assertIs<AppError.Security>(youtube.startWatchSession(Synthetic.video(1)).failure(), url)
        }
        assertEquals(rejected.size, sent.size)
        assertTrue(sent.all { it.endpoint == "player" })

        listOf(
            "https://s.youtube.com/api/stats/playback?docid=x",
            "https://www.youtube.com/api/stats/playback"
        ).forEach { url ->
            script = { if (it.endpoint == "player") Reply.Json(200, playerWith(url)) else Reply.Status(204) }
            val session = youtube.startWatchSession(Synthetic.video(1)).success()
            session.onProgress(0.seconds, isPlaying = true).success()
        }
        assertEquals(
            listOf("s.youtube.com", "www.youtube.com"),
            sent.filter { it.endpoint != "player" }.map { it.url.host }
        )
    }

    /**
     * Regression: YouTube answers the Cobalt identity's `player` with `UNPLAYABLE` and no `playbackTracking`, so no
     * watch session ever started. `player` goes out as the TV player identity (body and User-Agent) with the UTC day
     * number as `signatureTimestamp`; other endpoints keep the Cobalt identity.
     */
    @Test
    fun ac22PlayerIsSentAsTheTvPlayerIdentityWithASignatureTimestamp() = envTest {
        signIn("a")
        load("player", "history")
        val youtube = youtube()
        youtube.startWatchSession(Synthetic.video(1)).success()
        youtube.history().success()

        val (player, browse) = innerTube
        val body = Json.parseToJsonElement(player.body!!).jsonObject
        val client = body.getValue("context").jsonObject.getValue("client").jsonObject
        assertEquals(
            mapOf(
                "clientName" to "TVHTML5",
                "clientVersion" to "5.20260707",
                "deviceMake" to "Samsung",
                "deviceModel" to "UKS9800",
                "osName" to "Tizen",
                "osVersion" to "2.4.0",
                "userAgent" to SAMSUNG_UA,
            ),
            client.filterKeys { it != "hl" && it != "gl" }.mapValues { it.value.jsonPrimitive.content },
        )
        val sts = body.getValue("playbackContext").jsonObject.getValue("contentPlaybackContext").jsonObject
            .getValue("signatureTimestamp").jsonPrimitive.content
        assertEquals("20833", sts, "UTC day of the test clock (1_800_000_000 s)")
        assertEquals(listOf(SAMSUNG_UA), player.headers.getAll(HttpHeaders.UserAgent))
        assertEquals(listOf(TvClient.USER_AGENT), browse.headers.getAll(HttpHeaders.UserAgent))
    }

    @Test
    fun ac22StartSendsOnlyThePlayerRequest() = envTest {
        signIn("a")
        start()
        assertEquals(listOf("player"), sent.map { it.endpoint })
        assertEquals("synthVid001", innerTube.single().key)
        load("player-no-tracking", "player-bot-check")
        val youtube = youtube()
        val unsupported = assertIs<AppError.Unavailable>(youtube.startWatchSession(Synthetic.video(2)).failure())
        assertEquals(UnavailableReason.Unsupported, unsupported.reason)
        val bot = assertIs<AppError.Unavailable>(youtube.startWatchSession(Synthetic.video(3)).failure())
        assertEquals(UnavailableReason.BotCheck, bot.reason)
        assertEquals(3, sent.size)
    }

    @Test
    fun ac23PingsAreThrottledAndCarryConsistentSegments() = envTest {
        signIn("a")
        val session = start(InnerTubeEnv.Config.copy(watchtimeInterval = 10.seconds))
        for (second in 0..35) {
            session.onProgress(second.seconds, isPlaying = true).success()
            delay(1.seconds)
        }
        val kinds = stats.map { it.url.encodedPath.substringAfterLast('/') }
        assertEquals(listOf("playback", "watchtime", "watchtime", "watchtime"), kinds)
        session.onProgress(36.seconds, isPlaying = false).success()
        session.onProgress(36.seconds, isPlaying = false).success()
        session.onSeek(from = 36.seconds, to = 100.seconds).success()
        session.onProgress(100.seconds, isPlaying = true).success()
        delay(3.seconds)
        session.onProgress(103.seconds, isPlaying = true).success()
        session.finish(103.seconds).success()
        session.finish(104.seconds).success()

        assertEquals(7, stats.size, "playback + 3 throttled + pause + seek + finish; nothing for the second finish")
        stats.forEach { assertEquals("GET", it.method) }
        val queries = stats.map { it.query }
        val cpn = queries.first().getValue("cpn")
        assertTrue(Regex("[A-Za-z0-9_-]{16}").matches(cpn), cpn)
        queries.forEach { q ->
            assertEquals(cpn, q["cpn"])
            assertEquals("2", q["ver"])
            assertEquals("TVHTML5", q["c"])
            assertEquals("5.20260707", q["cver"])
            assertEquals("213.000", q["len"])
            assertEquals("synthVid001", q["docid"])
        }
        assertEquals("0.000", queries[0]["cmt"])
        val segments = queries.drop(1).map { Triple(it["st"], it["et"], it["cmt"]) }
        assertEquals(
            listOf(
                Triple("0.000", "10.000", "10.000"),
                Triple("10.000", "20.000", "20.000"),
                Triple("20.000", "30.000", "30.000"),
                Triple("30.000", "36.000", "36.000"),
                Triple("36.000", "36.000", "36.000"),
                Triple("100.000", "103.000", "103.000"),
            ),
            segments,
        )
        assertEquals(
            listOf("playing", "playing", "playing", "paused", "paused", "paused"),
            queries.drop(1).map { it["state"] }
        )
        assertEquals(listOf("1"), queries.mapNotNull { it["final"] })
        assertEquals("1", queries.last()["final"])
        // Segments never overlap: each starts at or after the end of the previous one.
        segments.zipWithNext().forEach { (a, b) -> assertTrue(b.first!!.toDouble() >= a.second!!.toDouble()) }
    }

    @Test
    fun ac24AFailedPingKeepsTheSessionAndTheNextCoversTheSegment() = envTest {
        signIn("a")
        val session = start()
        var watchtime = 0
        statsReply = {
            if ("watchtime" in it.url.encodedPath && watchtime++ == 1) Reply.Status(500) else Reply.Status(204)
        }
        for (second in 0..10) {
            session.onProgress(second.seconds, isPlaying = true).success()
            delay(1.seconds)
        }
        for (second in 11..20) {
            val result = session.onProgress(second.seconds, isPlaying = true)
            if (second == 20) assertEquals(500, assertIs<AppError.Http>(result.failure()).status) else result.success()
            delay(1.seconds)
        }
        // Attempts are throttled too: a failing host is not pinged on every tick.
        for (second in 21..29) {
            session.onProgress(second.seconds, isPlaying = true).success()
            delay(1.seconds)
        }
        assertEquals(3, stats.size)
        session.onProgress(30.seconds, isPlaying = true).success()
        val last = stats.last().query
        assertEquals("10.000" to "30.000", last["st"] to last["et"])
        assertTrue(logs.entries.any { "stats/watchtime ping failed" in it.message })
    }

    @Test
    fun ac24PingsAreNeverRetriedAutomatically() = envTest {
        signIn("a")
        val session = start()
        statsReply = { Reply.Io }
        assertIs<AppError.Network>(session.onProgress(0.seconds, isPlaying = true).failure())
        assertEquals(1, stats.size, "an IOException must not repeat a ping")
        delay(10.seconds)
        statsReply = { Reply.Status(503) }
        assertEquals(503, assertIs<AppError.Http>(session.onProgress(10.seconds, isPlaying = true).failure()).status)
        assertEquals(2, stats.size, "a 5xx must not repeat a ping")
        delay(10.seconds)
        statsReply = { Reply.Status(204) }
        session.onProgress(20.seconds, isPlaying = true).success()
        assertEquals(
            listOf("playback", "playback", "playback"),
            stats.map { it.url.encodedPath.substringAfterLast('/') }
        )
    }

    @Test
    fun ac23ASegmentNeverSpansASeekEvenIfThePingFails() = envTest {
        signIn("a")
        val session = start()
        session.onProgress(100.seconds, isPlaying = true).success()
        delay(5.seconds)
        statsReply = { Reply.Status(500) }
        session.onSeek(from = 105.seconds, to = 50.seconds).failure()
        statsReply = { Reply.Status(204) }
        delay(10.seconds)
        session.onProgress(60.seconds, isPlaying = true).success()
        val last = stats.last().query
        assertEquals("50.000" to "60.000", last["st"] to last["et"])
    }

    @Test
    fun ac23NothingIsReportedBeforeThePlaybackPingSucceeded() = envTest {
        signIn("a")
        val session = start()
        statsReply = { Reply.Status(500) }
        session.onProgress(0.seconds, isPlaying = true).failure()
        session.onProgress(1.seconds, isPlaying = false).success()
        session.onSeek(from = 1.seconds, to = 40.seconds).success()
        assertEquals(1, stats.size)
        statsReply = { Reply.Status(204) }
        delay(10.seconds)
        session.onProgress(40.seconds, isPlaying = true).success()
        delay(10.seconds)
        session.onProgress(50.seconds, isPlaying = true).success()
        val last = stats.last().query
        assertEquals("40.000" to "50.000", last["st"] to last["et"])
    }

    @Test
    fun ac25NoReportsAfterAnAccountSwitch() = envTest {
        signIn("a")
        val session = start()
        session.onProgress(0.seconds, isPlaying = true).success()
        signIn("b")
        val before = sent.size
        assertNotSignedIn(session.onProgress(20.seconds, isPlaying = true).failure())
        assertNotSignedIn(session.onSeek(20.seconds, 30.seconds).failure())
        assertNotSignedIn(session.finish(30.seconds).failure())
        assertEquals(before, sent.size)
    }

    @Test
    fun ac25APingDeliveredDuringASwitchIsNotReportedAgain() = envTest {
        val a = signIn("a")
        val b = signIn("b")
        repository.switchTo(a).success()
        val session = start()
        session.onProgress(0.seconds, isPlaying = true).success()
        delay(10.seconds)
        val gate = CompletableDeferred<Unit>()
        statsReply = { Reply.Gated(gate, Reply.Status(204)) }
        val ping = scope.async { session.onProgress(10.seconds, isPlaying = true) }
        scope.runCurrent()
        repository.switchTo(b).success()
        gate.complete(Unit)
        assertNotSignedIn(ping.await().failure())
        statsReply = { Reply.Status(204) }
        repository.switchTo(a).success()
        delay(10.seconds)
        session.onProgress(20.seconds, isPlaying = true).success()
        val last = stats.last().query
        assertEquals("10.000" to "20.000", last["st"] to last["et"])
    }

    @Test
    fun ac25NoReportsAfterSignOut() = envTest {
        val a = signIn("a")
        val session = start()
        session.onProgress(0.seconds, isPlaying = true).success()
        repository.signOut(a).success()
        val before = sent.size
        assertNotSignedIn(session.onProgress(20.seconds, isPlaying = false).failure())
        assertNotSignedIn(session.finish(30.seconds).failure())
        assertEquals(before, sent.size)
    }

    private fun assertNotSignedIn(error: AppError) {
        assertEquals(AuthRequiredReason.NotSignedIn, assertIs<AppError.AuthRequired>(error).reason)
    }

    private companion object {
        const val SAMSUNG_UA = "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) AppleWebKit/538.1 (KHTML, like Gecko) " +
            "Version/2.4.0 TV Safari/538.1"
    }
}
