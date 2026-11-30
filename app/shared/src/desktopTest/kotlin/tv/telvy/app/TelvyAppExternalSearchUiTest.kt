package tv.telvy.app

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.toRoute
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatform
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.SearchRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.VideoRoute
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.feature.search.SearchRequest
import tv.telvy.feature.search.SearchRequests
import tv.telvy.player.testing.PlayerFixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * voice-search AC-18: a video handed over by ExternalSearchActivity opens its details (VideoRoute) on every device
 * type, never the player; an external query shows Search.
 */
@OptIn(ExperimentalTestApi::class)
class TelvyAppExternalSearchUiTest : TelvyAppUiTest() {
    private val source = FakeYouTubeSource().apply {
        trendingResult = AppResult.Success(Page(listOf(Fixtures.video.copy(thumbnails = emptyList())), next = null))
    }
    private var enginesCreated = 0

    private fun ComposeUiTest.externalApp(deviceType: DeviceType, width: Dp, height: Dp) {
        start(
            module {
                single<YouTubeSource> { source }
                // AC-18: no PlayerController (no engine) may be created by an external request.
                single<PlayerEngine> {
                    enginesCreated++
                    error("an external request must not create a player")
                }
                single { SearchRequests() }
            },
        )
        app(deviceType, width, height)
    }

    private fun ComposeUiTest.stack(): List<String> = runOnIdle {
        nav.currentBackStack.value.mapNotNull { entry ->
            val d = entry.destination
            when {
                d.hasRoute<PlayerRoute>() -> "player"
                d.hasRoute<VideoRoute>() -> "video:" + entry.toRoute<VideoRoute>().videoId
                d.hasRoute<SearchRoute>() -> "search"
                d.hasRoute<HomeRoute>() -> "home"
                else -> null
            }
        }
    }

    @Test
    fun ac18PostedVideoOpensDetailsOnTvAndPhone() {
        val devices = listOf(
            Triple(DeviceType.Tv, 1920.dp, 1080.dp),
            Triple(DeviceType.Phone, 360.dp, 640.dp),
            Triple(DeviceType.Desktop, 1280.dp, 800.dp),
        )
        for ((device, width, height) in devices) {
            runComposeUiTest {
                externalApp(device, width, height)
                val navigation = KoinPlatform.getKoin().get<ExternalNavigation>()
                runOnIdle { navigation.post(PlayerFixtures.videoId) }
                waitForIdle()
                assertEquals(listOf("home", "video:${PlayerFixtures.videoId.value}"), stack(), device.name)
                assertNull(navigation.pending.value, device.name)
                assertEquals(0, enginesCreated, device.name)
                stopKoin()
            }
        }
    }

    @Test
    fun ac18ExternalQueryShowsSearch() = runComposeUiTest {
        externalApp(DeviceType.Tv, 1920.dp, 1080.dp)
        runOnIdle { KoinPlatform.getKoin().get<SearchRequests>().post(SearchRequest.ExternalQuery("cats")) }
        waitForIdle()
        assertEquals(TopLevelDestination.Search, currentDestination())
        assertEquals(0, enginesCreated)
    }
}
