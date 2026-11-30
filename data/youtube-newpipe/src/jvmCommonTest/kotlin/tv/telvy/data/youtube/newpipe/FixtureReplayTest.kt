package tv.telvy.data.youtube.newpipe

import kotlinx.coroutines.test.runTest
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.FakeClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days

/** Fixture replay does not depend on the time of the run or on per-request nonces (spec "Fixture policy"). */
class FixtureReplayTest : LogCheckingTest() {
    private val python = VideoId("rfscVS0vtbw")
    private val player = "https://youtubei.googleapis.com/youtubei/v1/player?prettyPrint=false"

    @Test
    fun replayMonthsAfterRecordingServesEveryRequestFromTheFixtures() = runTest {
        val recordedAt = FixtureDownloader(FixtureSupport.fixturesRoot.resolve("video-python").path).recordedAt
        val fixture = FixtureSupport.source("video-python", clock = FakeClock(recordedAt + 180.days))
        fixture.source.videoDetails(python).success()
        // The recorded URLs have long expired at this clock, so each call re-extracts with fresh `t`/`cpn` nonces.
        assertTrue(fixture.source.related(python).success().isNotEmpty())
        assertTrue(fixture.source.streams(python).success().video.isNotEmpty())
        assertTrue(fixture.requests.count("/player?") > 1, "expected re-extractions at a clock past `expire`")
        assertEquals(emptyList(), fixture.unexpectedRequests)
    }

    @Test
    fun replayPinsTheSourceClockToTheRecordingTime() = runTest {
        val fixture = FixtureSupport.source("video-python")
        val streams = fixture.source.streams(python).success()
        val recordedAt = (fixture.downloader as FixtureDownloader).recordedAt
        assertTrue(streams.expiresAt!! - recordedAt > FixtureSupport.defaultConfig.cacheTtl, "${streams.expiresAt}")
    }

    @Test
    fun urlKeyKeepsOnlySignificantQueryParameters() {
        assertEquals(
            FixtureRequestKey.url("$player&t=Pp7aZfrU-qQo&id=rfscVS0vtbw"),
            FixtureRequestKey.url("$player&t=5FcLK78nLIH9&id=rfscVS0vtbw"),
        )
        assertEquals("$player&id=rfscVS0vtbw", FixtureRequestKey.url("$player&t=x&id=rfscVS0vtbw&cpn=y"))
        assertNotEquals(
            FixtureRequestKey.url("$player&t=x&id=rfscVS0vtbw"),
            FixtureRequestKey.url("$player&t=x&id=dQw4w9WgXcQ"),
        )
        val timedText = "https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ&lang=en&fmt=vtt"
        assertEquals(timedText, FixtureRequestKey.url("$timedText&expire=1&signature=AB&ei=CD&ip=1.2.3.4"))
        assertEquals("https://www.youtube.com/sw.js_data", FixtureRequestKey.url("https://www.youtube.com/sw.js_data"))
    }

    @Test
    fun bodyHashIgnoresTheContentPlaybackNonceOnly() {
        fun body(cpn: String, videoId: String = "rfscVS0vtbw") =
            """{"context":{},"videoId":"$videoId","cpn":"$cpn","contentCheckOk":true}""".encodeToByteArray()
        assertEquals(
            FixtureRequestKey.bodyHash(body("lTD_4sEzeh8XsGq9")),
            FixtureRequestKey.bodyHash(body("GD8wTCSf0-1_dBNw"))
        )
        assertNotEquals(FixtureRequestKey.bodyHash(body("a")), FixtureRequestKey.bodyHash(body("a", "dQw4w9WgXcQ")))
        assertEquals(null, FixtureRequestKey.bodyHash(null))
    }
}
