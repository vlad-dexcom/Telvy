package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.CompletableDeferred
import org.koin.dsl.module
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.navigation.ChannelRoute
import tv.telvy.core.navigation.PlaylistRoute
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.youtube.api.ChannelDetails
import tv.telvy.data.youtube.api.ChannelTab
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PlaylistPage
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.data.youtube.testing.videoDetailsOf
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * video-card-menu AC-14 and AC-15 with the real NavHost: "Go to channel" closes the menu and shows the Channel screen
 * (one back-stack entry), also after a gated lookup of an ID-less card; Back from the Channel screen returns focus to
 * the invoking card.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class TelvyAppVideoCardMenuUiTest : TelvyAppUiTest() {
    private val previousLocale = Locale.getDefault()
    private val known = Fixtures.video.copy(id = Fixtures.video.id, title = "Known video", thumbnails = emptyList())
    private val idless = Fixtures.video.copy(
        id = tv.telvy.core.model.VideoId("idlessVid01"),
        title = "Idless video",
        channel = ChannelRef(null, "Sample Channel"),
        thumbnails = emptyList(),
    )
    private val playlist = Fixtures.playlist.copy(id = PlaylistId("PLsample"), title = "Sample list")
    private val source = FakeYouTubeSource().apply {
        channelResult = AppResult.Success(
            ChannelDetails(Fixtures.channel, "@sample", "", emptyList(), false, listOf(ChannelTab.Videos)),
        )
        channelTabResult = AppResult.Success(Page(emptyList(), next = null))
        playlistResult = AppResult.Success(PlaylistPage(playlist, null, Page(listOf(known, idless), next = null)))
        playlistItemsResult = AppResult.Success(Page(emptyList(), next = null))
        videoDetailsResult = AppResult.Success(videoDetailsOf(idless.copy(channel = Fixtures.video.channel)))
        trendingResult = AppResult.Success(Page(emptyList(), next = null))
        searchSuggestionsResult = AppResult.Success(emptyList())
    }
    private val focusable = SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused)

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restoreLocale() = Locale.setDefault(previousLocale)

    private fun test(block: ComposeUiTest.() -> Unit) = runDesktopComposeUiTest(1920, 1080) {
        start(module { single<YouTubeSource> { source } })
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(1920.dp, 1080.dp)) {
                TelvyAppContent(Modifier, DeviceType.Tv, nav) { appDestinations(nav) }
            }
        }
        waitForIdle()
        block()
    }

    private fun ComposeUiTest.channelEntries(): Int = runOnIdle {
        nav.currentBackStack.value.count { it.destination.hasRoute<ChannelRoute>() }
    }

    private fun ComposeUiTest.onPlaylist(): Boolean =
        runOnIdle { nav.currentDestination?.hasRoute<PlaylistRoute>() == true }

    private fun ComposeUiTest.holdOk() {
        onRoot().performKeyPress(KeyEvent(Key.DirectionCenter, KeyEventType.KeyDown))
        mainClock.advanceTimeBy(LongPress)
        onRoot().performKeyPress(KeyEvent(Key.DirectionCenter, KeyEventType.KeyUp))
        waitForIdle()
    }

    private fun ComposeUiTest.openPlaylistMenu(tag: String) {
        runOnIdle { nav.navigate(PlaylistRoute("PLsample")) }
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        onNodeWithTag(tag).performSemanticsAction(SemanticsActions.RequestFocus)
        waitForIdle()
        holdOk()
        waitUntil { onAllNodes(hasText("Go to channel") and focusable).fetchSemanticsNodes().isNotEmpty() }
    }

    /** AC-14 (known ID) and AC-15 (Back from the Channel screen returns focus to the invoking card). */
    @Test
    fun ac14KnownIdOpensChannelOnceAndAc15BackReturnsToCard() = test {
        val tag = "playlist:item:${known.id.value}"
        openPlaylistMenu(tag)
        press(Key.DirectionCenter)
        waitUntil(timeoutMillis = 5_000) { channelEntries() == 1 && !onPlaylist() }
        waitForIdle()
        assertEquals(1, channelEntries())
        assertTrue(onAllNodes(hasText("Go to channel")).fetchSemanticsNodes().isEmpty())
        press(Key.Back)
        waitUntil(timeoutMillis = 5_000) { onPlaylist() }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodes(hasTestTag(tag) and isFocused()).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(tag).assertIsFocused()
    }

    /** AC-14 (ID-less, gated lookup): busy "Opening channel…", a second press does nothing, the release navigates. */
    @Test
    fun ac14IdLessCardNavigatesAfterLookup() = test {
        val gate = CompletableDeferred<Unit>()
        source.videoDetailsGate = gate
        openPlaylistMenu("playlist:item:${idless.id.value}")
        press(Key.DirectionCenter)
        onNode(hasText("Opening channel…") and focusable).assertIsFocused()
        press(Key.DirectionCenter)
        assertEquals(0, channelEntries())
        gate.complete(Unit)
        waitUntil(timeoutMillis = 5_000) { channelEntries() == 1 }
        waitForIdle()
        assertEquals(1, source.calls.count { it.startsWith("videoDetails") })
        assertEquals(1, channelEntries())
        assertTrue(source.calls.any { it == "channel(${Fixtures.channel.id})" })
    }

    private companion object {
        const val LongPress = 1_000L
    }
}
