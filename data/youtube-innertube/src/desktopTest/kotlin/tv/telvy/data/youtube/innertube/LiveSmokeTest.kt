// Developer-only tasks against real YouTube; no DispatcherProvider to inject here.
@file:Suppress("InjectDispatcher")

package tv.telvy.data.youtube.innertube

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.withContext
import org.junit.Assume
import tv.telvy.core.common.DefaultDispatcherProvider
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.network.createHttpClient
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.data.auth.DefaultAuthRepository
import tv.telvy.data.auth.InnerTubeAccountProfileSource
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.testing.AuthenticatedScenario
import tv.telvy.data.youtube.testing.AuthenticatedYouTubeContract
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * `./gradlew :data:youtube-innertube:liveSmokeTest` (never part of `check`): the contract against real YouTube with
 * a dedicated test account. IDs come from TELVY_LIVE_VIDEO / TELVY_LIVE_CHANNEL / TELVY_LIVE_PLAYLIST (a playlist of
 * the test account). Skipped unless `telvy.live=true`.
 */
class LiveSmokeTest : AuthenticatedYouTubeContract() {
    private val live = System.getProperty("telvy.live") == "true"

    override val scenario = AuthenticatedScenario(
        videoId = VideoId(System.getenv("TELVY_LIVE_VIDEO") ?: "dQw4w9WgXcQ"),
        channelId = ChannelId(System.getenv("TELVY_LIVE_CHANNEL") ?: "UCuAXFkgsw1L7xaCfnd5JJOw"),
        playlistId = PlaylistId(System.getenv("TELVY_LIVE_PLAYLIST") ?: "WL"),
        maxPages = 20,
    )

    override val timeout: Duration = 10.minutes

    override fun onContractTest(name: String) {
        Assume.assumeTrue("live smoke test only (telvy.live=true)", live)
    }

    override suspend fun TestScope.createSignedIn(): AuthenticatedYouTube {
        withContext(Dispatchers.IO) { LiveAccount.ensureSignedIn() }
        return InnerTubeFactory.create(
            null,
            LiveAccount.networkConfig,
            InnerTubeConfig("en", "US"),
            LiveAccount.repository,
            LiveAccount.repository,
        )
    }

    override suspend fun TestScope.createSignedOut(): AuthenticatedYouTube {
        val guest = DefaultAuthRepository(
            InMemorySecureStorage(),
            createHttpClient(LiveAccount.networkConfig),
            InnerTubeAccountProfileSource(createHttpClient(LiveAccount.networkConfig)),
            Clock.System,
            DefaultDispatcherProvider,
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
        )
        return InnerTubeFactory.create(null, LiveAccount.networkConfig, InnerTubeConfig("en", "US"), guest, guest)
    }
}
