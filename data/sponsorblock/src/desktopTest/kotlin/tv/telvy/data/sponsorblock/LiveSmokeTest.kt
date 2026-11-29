package tv.telvy.data.sponsorblock

import kotlinx.coroutines.test.runTest
import org.junit.Assume
import tv.telvy.core.common.DefaultDispatcherProvider
import tv.telvy.core.network.NetworkConfig
import tv.telvy.data.thirdparty.testing.FakeSponsorBlockCategories
import tv.telvy.data.thirdparty.testing.ThirdPartyFixtures
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

/** `./gradlew :data:sponsorblock:liveSmokeTest` (never part of `check`): one lookup against the real API. */
class LiveSmokeTest {
    @Test
    fun fixtureVideoHasSegments() = runTest(timeout = 1.minutes) {
        Assume.assumeTrue("live smoke test only (telvy.live=true)", System.getProperty("telvy.live") == "true")
        val client = createSponsorBlockHttpClient(NetworkConfig(userAgent = "Telvy/live"))
        val service = SponsorBlockService(
            httpClient = { client },
            settings = InMemorySettings(),
            categories = FakeSponsorBlockCategories(),
            dispatchers = DefaultDispatcherProvider,
            clock = Clock.System,
            scope = backgroundScope,
        )
        val segments = service.segments(ThirdPartyFixtures.videoId)
        println("SponsorBlock live: ${segments.size} segments")
        assertTrue(segments.isNotEmpty())
        client.close()
    }
}
