package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.safeContentPadding
import tv.telvy.core.navigation.ChannelRoute
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.PlaylistRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.VideoRoute
import tv.telvy.core.navigation.channelIdOrNull
import tv.telvy.core.navigation.navigateToTopLevel
import tv.telvy.core.navigation.openPlayer
import tv.telvy.core.navigation.playlistIdOrNull
import tv.telvy.core.navigation.replacePlayer
import tv.telvy.core.navigation.videoIdOrNull
import tv.telvy.core.ui.ValidArgument
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** features-public AC-6 (routes, invalid IDs) and AC-7 (navigation chrome rules) in the app shell. */
@OptIn(ExperimentalTestApi::class)
class TelvyAppNavigationUiTest : TelvyAppUiTest() {
    private var detailPadding: PaddingValues? = null

    private val previousLocale = Locale.getDefault()

    /** Stand-in for YouTubeSource requests: destinations record the IDs they would load. */
    private val loads = mutableListOf<String>()

    private val videoId = "aaaaaaaaaaa"
    private val channelId = "UC" + "c".repeat(22)

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restoreLocale() = Locale.setDefault(previousLocale)

    @Composable
    private fun Loaded(tag: String, id: String) {
        LaunchedEffect(id) { loads += id }
        Box(Modifier.fillMaxSize().testTag(tag)) { BasicText("$tag:$id") }
    }

    private fun ComposeUiTest.detailApp(deviceType: DeviceType, width: Dp, height: Dp) {
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(width, height)) {
                TelvyAppContent(Modifier, deviceType, nav) {
                    appDestinations(nav)
                    composable<VideoRoute> { entry ->
                        detailPadding = safeContentPadding
                        ValidArgument(entry.toRoute<VideoRoute>().videoIdOrNull()) { Loaded("video", it.value) }
                    }
                    composable<PlayerRoute> { entry ->
                        ValidArgument(entry.toRoute<PlayerRoute>().videoIdOrNull()) { Loaded("player", it.value) }
                    }
                    composable<ChannelRoute> { entry ->
                        ValidArgument(entry.toRoute<ChannelRoute>().channelIdOrNull()) { Loaded("channel", it.value) }
                    }
                    composable<PlaylistRoute> { entry ->
                        val id = entry.toRoute<PlaylistRoute>().playlistIdOrNull()
                        ValidArgument(id) { Loaded("playlist", it.value) }
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.go(block: androidx.navigation.NavHostController.() -> Unit) {
        runOnIdle { nav.block() }
        waitForIdle()
    }

    private fun ComposeUiTest.chromeShown(): Boolean =
        runCatching { item(TopLevelDestination.Home).assertExists() }.isSuccess

    /** AC-6: valid IDs round-trip through the NavHost; invalid ones show "not found" without loading anything. */
    @Test
    fun ac6RoutesRoundTripAndInvalidIdsShowNotFound() = runComposeUiTest {
        start()
        detailApp(DeviceType.Desktop, 1280.dp, 800.dp)
        go { navigate(VideoRoute(videoId)) }
        onNodeWithText("video:$videoId").assertExists()
        go { navigate(ChannelRoute(channelId)) }
        onNodeWithText("channel:$channelId").assertExists()
        go { navigate(PlaylistRoute("PLabc")) }
        onNodeWithText("playlist:PLabc").assertExists()
        go { navigate(PlayerRoute(videoId, playlistId = "PLabc", startPositionMs = 42_000)) }
        onNodeWithText("player:$videoId").assertExists()
        val player = runOnIdle { nav.currentBackStackEntry!!.toRoute<PlayerRoute>() }
        assertEquals(PlayerRoute(videoId, "PLabc", 42_000), player)
        assertEquals(listOf(videoId, channelId, "PLabc", videoId), loads)

        loads.clear()
        listOf(VideoRoute("x"), ChannelRoute("abc"), PlaylistRoute(""), PlayerRoute("bad")).forEach { route ->
            go { navigate(route) }
            onNodeWithText("This content was not found.").assertExists()
            onNodeWithText("Retry").assertDoesNotExist()
        }
        assertEquals(emptyList(), loads)
    }

    /** AC-7: chrome on the top-level destinations only; Back from a detail route returns to the previous one. */
    @Test
    fun ac7ChromeOnlyOnTopLevelDestinations() = runComposeUiTest {
        start()
        detailApp(DeviceType.Desktop, 1280.dp, 800.dp)
        TopLevelDestination.entries.forEach { destination ->
            go { navigateToTopLevel(destination) }
            assertEquals(true, chromeShown(), destination.name)
        }
        go { navigateToTopLevel(TopLevelDestination.Search) }
        listOf(VideoRoute(videoId), ChannelRoute(channelId), PlaylistRoute("PLabc"), PlayerRoute(videoId)).forEach {
            go { navigate(it) }
            assertEquals(false, chromeShown(), it.toString())
        }
        repeat(4) { go { popBackStack() } }
        assertEquals(TopLevelDestination.Search, currentDestination())
        assertEquals(true, chromeShown())
    }

    /** AC-7: replacePlayer keeps the back-stack size; the player is full-window (no TV overscan padding). */
    @Test
    fun ac7PlayerIsFullWindowAndReplacePlayerKeepsTheStack() = runComposeUiTest {
        start()
        detailApp(DeviceType.Tv, 1920.dp, 1080.dp)
        go { navigate(VideoRoute(videoId)) }
        // The 1920×1080 app is centered in the smaller test window, so sizes are compared, not offsets.
        val video = onNodeWithTag("video").getBoundsInRoot()
        // designsystem-v2 §3.5a: the shell never pads; a detail route fills the window and gets the overscan
        // (48/27dp) as its safe content padding, applied once by the screen.
        assertEquals(1920.dp, video.width, "detail routes are not padded by the shell")
        assertEquals(1080.dp, video.height)
        assertEquals(PaddingValues(horizontal = 48.dp, vertical = 27.dp), detailPadding, "the TV overscan, once")
        go { openPlayer(PlayerRoute(videoId)) }
        waitUntil { onNodeWithTag("player").getBoundsInRoot().width == 1920.dp }
        assertEquals(1080.dp, onNodeWithTag("player").getBoundsInRoot().height, "the player is full window")
        val size = runOnIdle { nav.currentBackStack.value.size }
        go { replacePlayer(PlayerRoute("bbbbbbbbbbb")) }
        assertEquals(size, runOnIdle { nav.currentBackStack.value.size })
        onNodeWithText("player:bbbbbbbbbbb").assertExists()
        go { popBackStack() }
        onNodeWithText("video:$videoId").assertExists()
    }
}
