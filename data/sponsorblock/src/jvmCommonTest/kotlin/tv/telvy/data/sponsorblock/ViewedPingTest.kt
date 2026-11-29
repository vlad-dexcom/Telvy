@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.sponsorblock

import io.ktor.client.engine.mock.respondError
import io.ktor.client.engine.mock.respondOk
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.core.model.Segment
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.settings.AppSettings
import tv.telvy.data.thirdparty.api.VideoIdHash
import tv.telvy.player.api.SegmentAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Spec §3.3.3 "viewed" ping on the synthetic bucket (sponsor 10–20 s, selfpromo 50–60 s, interaction 70–80 s). */
class ViewedPingTest {
    private val video = SponsorBlockEnv.synthetic
    private val merged = Segment(10.seconds, 60.seconds, SegmentCategory.Sponsor)

    private fun pingTest(block: suspend SponsorBlockEnv.(TestScope) -> Unit) = runTest {
        SponsorBlockEnv(this).apply {
            handler = { request ->
                if (request.url.encodedPath.startsWith("/api/skipSegments/")) {
                    respondJson(synthetic("sponsorblock-edge.synthetic.json"))
                } else {
                    respondOk()
                }
            }
        }.block(this)
    }

    @Test
    fun ac16PingIsOffByDefault() = pingTest { scope ->
        service.segments(video)
        service.reportSkipped(video, merged)
        scope.runCurrent()
        assertTrue(pings.isEmpty())
    }

    @Test
    fun ac16MergedSkipPingsEveryCoveredUuidOnceAndOnlyOncePerPlayback() = pingTest { scope ->
        settings.set(AppSettings.SponsorBlockSendViews, true)
        service.segments(video)
        service.reportSkipped(video, merged)
        scope.runCurrent()
        assertEquals(
            setOf("uuid-valid-sponsor", "uuid-valid-selfpromo"),
            pings.map { it.url.parameters["UUID"] }.toSet(),
        )
        assertEquals(2, pings.size)
        service.reportSkipped(video, merged)
        service.reportSkipped(video, Segment(10.seconds, 20.seconds, SegmentCategory.Sponsor))
        scope.runCurrent()
        assertEquals(2, pings.size)
        // A new playback (a new segments() call) may ping again.
        service.segments(video)
        service.reportSkipped(video, Segment(9.6.seconds, 20.4.seconds, SegmentCategory.Sponsor))
        scope.runCurrent()
        assertEquals(3, pings.size)
    }

    @Test
    fun ac16OnlySkipOrAskCategoriesWithinHalfASecondArePinged() = pingTest { scope ->
        settings.set(AppSettings.SponsorBlockSendViews, true)
        service.segments(video)
        categories.setAction(SegmentCategory.SelfPromo, SegmentAction.Show)
        service.reportSkipped(video, Segment(10.6.seconds, 60.seconds, SegmentCategory.Sponsor))
        scope.runCurrent()
        assertTrue(pings.isEmpty())
        service.reportSkipped(video, Segment(10.5.seconds, 79.5.seconds, SegmentCategory.Sponsor))
        scope.runCurrent()
        assertEquals(listOf("uuid-valid-sponsor", "uuid-valid-interaction"), pings.map { it.url.parameters["UUID"] })
    }

    @Test
    fun ac16PingNeedsSponsorBlockEnabledAtTheMomentOfTheSkip() = pingTest { scope ->
        settings.set(AppSettings.SponsorBlockSendViews, true)
        service.segments(video)
        settings.set(AppSettings.SponsorBlockEnabled, false)
        service.reportSkipped(video, merged)
        scope.runCurrent()
        assertTrue(pings.isEmpty())
    }

    @Test
    fun ac16FailedPingIsNotRetriedAndDoesNotThrow() = pingTest { scope ->
        settings.set(AppSettings.SponsorBlockSendViews, true)
        service.segments(video)
        handler = { respondError(HttpStatusCode.InternalServerError) }
        service.reportSkipped(video, Segment(10.seconds, 20.seconds, SegmentCategory.Sponsor))
        scope.runCurrent()
        handler = { error("network down") }
        service.reportSkipped(video, Segment(50.seconds, 60.seconds, SegmentCategory.SelfPromo))
        scope.runCurrent()
        assertEquals(2, pings.size)
        service.reportSkipped(video, merged)
        scope.runCurrent()
        assertEquals(2, pings.size)
    }

    @Test
    fun ac4ViewedPingIsAPostWithOnlyTheUuidAndNoBody() = pingTest { scope ->
        settings.set(AppSettings.SponsorBlockSendViews, true)
        service.segments(video)
        service.reportSkipped(video, Segment(10.seconds, 20.seconds, SegmentCategory.Sponsor))
        scope.runCurrent()
        val ping = pings.single()
        assertEquals(HttpMethod.Post, ping.method)
        assertEquals("sponsor.ajay.app", ping.url.host)
        assertEquals(setOf("UUID"), ping.url.parameters.names())
        assertEquals("uuid-valid-sponsor", ping.url.parameters["UUID"])
        assertEquals("", ping.bodyText())
        val everything = ping.url.toString() + ping.headers.allValues()
        assertFalse(video.value in everything)
        assertFalse(VideoIdHash.prefix(video) in everything)
    }

    @Test
    fun ac16UnknownPlaybackPingsNothing() = pingTest { scope ->
        settings.set(AppSettings.SponsorBlockSendViews, true)
        service.reportSkipped(video, merged)
        scope.runCurrent()
        assertTrue(requests.isEmpty())
    }
}
