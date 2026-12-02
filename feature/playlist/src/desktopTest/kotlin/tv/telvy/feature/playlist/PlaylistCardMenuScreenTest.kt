@file:OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)

package tv.telvy.feature.playlist

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.withKeyDown
import kotlinx.coroutines.CompletableDeferred
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PlaylistPage
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** video-card-menu AC-10, AC-12, AC-13, AC-14, AC-15, AC-17 on Playlist (§3.3). */
class PlaylistCardMenuScreenTest {
    private val previous = Locale.getDefault()

    /** Entry 2 belongs to another channel than the playlist owner. */
    private val other = ChannelId("UC" + "k".repeat(22))
    private val videos = PlaylistFixtures.videos(0..3).mapIndexed { i, v ->
        if (i == 2) v.copy(channel = ChannelRef(other, "Other")) else v
    }
    private val fake = FakeYouTubeSource().apply {
        playlistResult = AppResult.Success(PlaylistPage(PlaylistFixtures.playlist, null, Page(videos, null)))
    }
    private val gate = CompletableDeferred<Unit>().apply { complete(Unit) }
    private var held = gate
    private val source = object : YouTubeSource by fake {
        override suspend fun playlist(id: PlaylistId) = held.await().let { fake.playlist(id) }
    }
    private val played = mutableListOf<VideoId>()
    private val channels = mutableListOf<ChannelId>()
    private val focusable = SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused)

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private fun ComposeUiTest.playlist(window: TestWindow) {
        val viewModel = PlaylistViewModel(PlaylistFixtures.playlist.id, source)
        setContent {
            Window(window) {
                PlaylistScreen(viewModel, onPlay = { v, _ -> played += v }, onOpenChannel = { channels += it })
            }
        }
    }

    private fun item(n: Int) = PlaylistTags.item(PlaylistFixtures.videoId(n))

    private fun ComposeUiTest.menuOpen() =
        onAllNodes(hasText("Go to channel") and focusable).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.holdOk() {
        onRoot().performKeyPress(KeyEvent(Key.DirectionCenter, KeyEventType.KeyDown))
        mainClock.advanceTimeBy(LongPress)
        onRoot().performKeyPress(KeyEvent(Key.DirectionCenter, KeyEventType.KeyUp))
        waitForIdle()
    }

    /** AC-10, AC-14, AC-15: the menu opens on an entry; Go to channel opens the video's (not the owner's) channel. */
    @Test
    fun ac10TvEntryOpensVideosChannel() = windowTest(TestWindow.Tv) {
        playlist(TestWindow.Tv)
        awaitTag(item(2))
        onNodeWithTag(item(2)).performSemanticsAction(SemanticsActions.RequestFocus)
        waitForIdle()
        holdOk()
        assertTrue(menuOpen())
        onNode(hasText("Go to channel") and focusable).assertIsFocused()
        assertTrue(played.isEmpty())
        press(Key.Back)
        onNodeWithTag(item(2)).assertIsFocused()
        holdOk()
        press(Key.DirectionCenter)
        assertEquals(listOf(other), channels)
        assertNotEquals(PlaylistFixtures.playlist.owner?.id, other)
        assertTrue(!menuOpen())
    }

    /** AC-10: placeholder slots have no menu. */
    @Test
    fun ac10PlaceholdersHaveNoMenu() = windowTest(TestWindow.Tv) {
        held = CompletableDeferred()
        playlist(TestWindow.Tv)
        awaitTag(PlaylistTags.placeholder(0))
        val labels = onNodeWithTag(PlaylistTags.placeholder(0)).fetchSemanticsNode().config
            .getOrElseNullable(SemanticsActions.CustomActions) { null }.orEmpty().map { it.label }
        assertTrue("Go to channel" !in labels)
        held.complete(Unit)
    }

    /** AC-12 (Phone): long tap → sheet; tap → plays. AC-17: custom actions. */
    @Test
    fun ac12PhoneAndAc17Accessibility() = windowTest(TestWindow.Phone) {
        playlist(TestWindow.Phone)
        awaitTag(item(1))
        val actions = onNodeWithTag(item(1)).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("More options", "Go to channel"), actions.map { it.label })
        onNodeWithTag(item(1)).performTouchInput { longClick() }
        waitForIdle()
        assertTrue(menuOpen())
        press(Key.Back)
        onNodeWithTag(item(1)).performTouchInput { click() }
        waitForIdle()
        assertEquals(listOf(PlaylistFixtures.videoId(1)), played)
    }

    /** AC-13 (Desktop): right-click and Shift+F10. */
    @Test
    fun ac13Desktop() = windowTest(TestWindow.Desktop) {
        playlist(TestWindow.Desktop)
        awaitTag(item(1))
        onNodeWithTag(item(1)).performMouseInput { rightClick() }
        waitForIdle()
        assertTrue(menuOpen())
        press(Key.Escape)
        onNodeWithTag(item(1)).assertIsFocused()
        onRoot().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F10) } }
        waitForIdle()
        assertTrue(menuOpen())
    }

    private companion object {
        const val LongPress = 1_000L
    }
}
