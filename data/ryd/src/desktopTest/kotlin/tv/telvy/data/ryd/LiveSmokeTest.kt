package tv.telvy.data.ryd

import kotlinx.coroutines.test.runTest
import org.junit.Assume
import tv.telvy.core.common.DefaultDispatcherProvider
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.settings.AppSettings
import tv.telvy.data.thirdparty.testing.ThirdPartyFixtures
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

/** `./gradlew :data:ryd:liveSmokeTest` (never part of `check`): one lookup against the real API. */
class LiveSmokeTest {
    @Test
    fun fixtureVideoHasVotes() = runTest(timeout = 1.minutes) {
        Assume.assumeTrue("live smoke test only (telvy.live=true)", System.getProperty("telvy.live") == "true")
        val client = createRydHttpClient(NetworkConfig(userAgent = "Telvy/live"))
        val settings = InMemorySettings().apply { set(AppSettings.ReturnDislikeEnabled, true) }
        val service = RydService({ client }, settings, DefaultDispatcherProvider, Clock.System, backgroundScope)
        val votes = assertNotNull(service.votes(ThirdPartyFixtures.videoId))
        println("RYD live: ${votes.dislikes} dislikes")
        client.close()
    }
}
