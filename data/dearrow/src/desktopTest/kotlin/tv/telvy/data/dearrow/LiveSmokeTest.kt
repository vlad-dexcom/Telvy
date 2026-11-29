package tv.telvy.data.dearrow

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

/** `./gradlew :data:dearrow:liveSmokeTest` (never part of `check`): one lookup against the real API. */
class LiveSmokeTest {
    @Test
    fun fixtureVideoHasBranding() = runTest(timeout = 1.minutes) {
        Assume.assumeTrue("live smoke test only (telvy.live=true)", System.getProperty("telvy.live") == "true")
        val client = createDeArrowHttpClient(NetworkConfig(userAgent = "Telvy/live"))
        val settings = InMemorySettings().apply { set(AppSettings.DeArrowEnabled, true) }
        val service = DeArrowService({ client }, settings, DefaultDispatcherProvider, Clock.System, backgroundScope)
        val branding = assertNotNull(service.branding(ThirdPartyFixtures.videoId))
        println("DeArrow live: title=${branding.title != null}, thumbnail=${branding.thumbnail}")
        client.close()
    }
}
