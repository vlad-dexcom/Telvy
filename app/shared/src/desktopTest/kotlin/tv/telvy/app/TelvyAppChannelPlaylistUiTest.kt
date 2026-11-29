package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import org.koin.dsl.module
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.ChannelRoute
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.PlaylistRoute
import tv.telvy.core.navigation.VideoRoute
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.youtube.api.ChannelDetails
import tv.telvy.data.youtube.api.ChannelTab
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PlaylistPage
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * features-public AC-48 (ChannelRoute/PlaylistRoute registered with the real screens and ViewModels from Koin) and
 * the PR-D part of AC-51 (channel/playlist cards follow the per-device video flow). Video/Player destinations are
 * stubs until PR-C registers them.
 */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion, plus navigation helpers.
class TelvyAppChannelPlaylistUiTest : TelvyAppUiTest() {
    private val previousLocale = Locale.getDefault()
    private val video = Fixtures.video.copy(id = VideoId("vvvvvvvvvv1"), title = "Channel video")
    private val playlist = Fixtures.playlist.copy(id = PlaylistId("PLsample"), title = "Sample list")
    private val source = FakeYouTubeSource().apply {
        channelResult = AppResult.Success(
            ChannelDetails(Fixtures.channel, "@sample", "", emptyList(), false, listOf(ChannelTab.Videos)),
        )
        channelTabResult = AppResult.Success(
            Page(listOf(ContentItem.VideoItem(video), ContentItem.PlaylistItem(playlist)), next = null),
        )
        playlistResult = AppResult.Success(PlaylistPage(playlist, null, Page(listOf(video), next = null)))
    }

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restoreLocale() = Locale.setDefault(previousLocale)

    private fun test(deviceType: DeviceType, block: ComposeUiTest.() -> Unit) {
        val (width, height) = when (deviceType) {
            DeviceType.Tv -> 1920 to 1080
            DeviceType.Phone -> 360 to 640
            DeviceType.Desktop -> 1280 to 800
        }
        runDesktopComposeUiTest(width, height) {
            start(module { single<YouTubeSource> { source } })
            setContent {
                nav = rememberNavController()
                TelvyAppContent(Modifier, deviceType, nav) {
                    appDestinations(nav)
                    composable<VideoRoute> { Stub("video:${it.toRoute<VideoRoute>().videoId}") }
                    composable<PlayerRoute> { entry ->
                        val route = entry.toRoute<PlayerRoute>()
                        Stub("player:${route.videoId}:${route.playlistId}")
                    }
                }
            }
            waitForIdle()
            block()
        }
    }

    @androidx.compose.runtime.Composable
    private fun Stub(text: String) {
        Box(Modifier.fillMaxSize().testTag("stub")) { BasicText(text) }
    }

    private fun ComposeUiTest.go(block: NavHostController.() -> Unit) {
        runOnIdle { nav.block() }
        waitForIdle()
    }

    private fun ComposeUiTest.click(text: String) {
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
        onNode(hasText(text)).performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.routes(): List<String> = runOnIdle {
        nav.currentBackStack.value.mapNotNull { entry ->
            val destination = entry.destination
            when {
                destination.hasRoute<ChannelRoute>() -> "channel"
                destination.hasRoute<PlaylistRoute>() -> "playlist"
                destination.hasRoute<VideoRoute>() -> "video"
                destination.hasRoute<PlayerRoute>() -> "player"
                else -> null
            }
        }
    }

    /** AC-48, AC-51 (TV): a channel video card opens the player directly; a playlist card opens the playlist. */
    @Test
    fun ac48Ac51TvChannelCardsOpenPlayerAndPlaylist() = test(DeviceType.Tv) {
        go { navigate(ChannelRoute(Fixtures.channel.id.value)) }
        click("Channel video")
        onNodeWithText("player:vvvvvvvvvv1:null").assertExists()
        assertEquals(listOf("channel", "player"), routes())
        go { popBackStack() }
        click("Sample list")
        assertEquals(listOf("channel", "playlist"), routes())
    }

    /** AC-48, AC-51 (Phone, Desktop): a channel video card opens the video details first. */
    @Test
    fun ac48Ac51PhoneAndDesktopChannelCardOpensDetails() {
        listOf(DeviceType.Phone, DeviceType.Desktop).forEach { deviceType ->
            test(deviceType) {
                go { navigate(ChannelRoute(Fixtures.channel.id.value)) }
                click("Channel video")
                onNodeWithText("video:vvvvvvvvvv1").assertExists()
                assertEquals(listOf("channel", "video"), routes(), deviceType.name)
            }
            org.koin.core.context.stopKoin()
        }
    }

    /** AC-48: Play all and an item open the player in playlist context; the owner row opens the channel. */
    @Test
    fun ac48PlaylistPlaysInContextAndOpensOwner() = test(DeviceType.Desktop) {
        go { navigate(PlaylistRoute("PLsample")) }
        click("Play all")
        onNodeWithText("player:vvvvvvvvvv1:PLsample").assertExists()
        go { popBackStack() }
        click("Channel video")
        assertEquals(listOf("playlist", "player"), routes())
        go { popBackStack() }
        // The owner row (the item card also names the channel).
        onNode(androidx.compose.ui.test.hasTestTag("playlist:owner")).performClick()
        waitForIdle()
        assertEquals(listOf("playlist", "channel"), routes())
    }

    /** AC-6 with the real screens: invalid IDs show "not found" and make no YouTubeSource call. */
    @Test
    fun ac6InvalidChannelAndPlaylistIdsMakeNoRequest() = test(DeviceType.Desktop) {
        listOf(ChannelRoute("abc"), PlaylistRoute("")).forEach { route ->
            go { navigate(route) }
            onNodeWithText("This content was not found.").assertExists()
        }
        assertTrue(source.calls.isEmpty())
    }
}
