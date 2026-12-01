package tv.telvy.feature.search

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
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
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
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.SearchFilter
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** video-card-menu AC-9, AC-12, AC-13, AC-14, AC-15, AC-17 on Search (§3.3, §3.5). */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion, plus helpers.
class SearchCardMenuScreenTest {
    private val previous = Locale.getDefault()
    private val channel = ContentItem.ChannelItem(
        Channel(ChannelId("UC" + "d".repeat(22)), "Cat Channel", emptyList(), 1_000),
        description = null,
        videoCount = 3,
    )
    private val playlist = ContentItem.PlaylistItem(
        Playlist(PlaylistId("PLcats"), "Cat playlist", ChannelRef(channel.channel.id, "Cat Channel"), 4),
    )
    private val source = FakeYouTubeSource().apply {
        searchResult = searchResult(listOf(videoItem(1), channel, playlist, videoItem(2)))
    }
    private val opened = mutableListOf<String>()
    private lateinit var viewModel: SearchViewModel

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private fun ComposeUiTest.search(device: DeviceType = DeviceType.Tv, width: Int = 1920, height: Int = 1080) {
        viewModel = SearchViewModel(source, InMemoryHistory(), InMemorySettings())
        setContent {
            Box(Modifier.requiredSize(width.dp, height.dp)) {
                TelvyRoot(deviceType = device) {
                    SearchScreen(
                        viewModel,
                        onOpenVideo = { opened += "video:${it.value}" },
                        onOpenChannel = { opened += "channel:${it.value}" },
                        onOpenPlaylist = { opened += "playlist:${it.value}" },
                    )
                }
            }
        }
        runOnIdle { viewModel.submit("cats") }
        waitUntil { exists(videoTag) }
        waitForIdle()
    }

    private val videoTag = SearchTags.result(itemKey(videoItem(1)))
    private val channelTag = SearchTags.result(itemKey(channel))
    private val playlistTag = SearchTags.result(itemKey(playlist))
    private val focusable = SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused)

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.menuOpen() =
        onAllNodes(hasText("Go to channel") and focusable).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.holdOk() {
        onRoot().performKeyPress(KeyEvent(Key.DirectionCenter, KeyEventType.KeyDown))
        mainClock.advanceTimeBy(LongPress)
        onRoot().performKeyPress(KeyEvent(Key.DirectionCenter, KeyEventType.KeyUp))
        waitForIdle()
    }

    private fun ComposeUiTest.focus(tag: String) {
        onNodeWithTag(tag).performSemanticsAction(SemanticsActions.RequestFocus)
        waitForIdle()
    }

    /** AC-9: video results (All, Videos) open the menu; typed keys do not reach the field; a new query closes it. */
    @Test
    fun ac9TvVideoResultsMenu() = runDesktopComposeUiTest(1920, 1080) {
        search()
        focus(videoTag)
        holdOk()
        assertTrue(menuOpen())
        onNode(hasText("Go to channel") and focusable).assertIsFocused()
        press(Key.A)
        press(Key.Spacebar)
        assertEquals("cats", viewModel.state.value.query, "typed keys never reach the search field")
        // AC-15: Back returns to the card.
        press(Key.Back)
        assertTrue(!menuOpen())
        onNodeWithTag(videoTag).assertIsFocused()

        listOf(channelTag, playlistTag).forEach { tag ->
            val labels = onNodeWithTag(tag).fetchSemanticsNode().config
                .getOrElseNullable(SemanticsActions.CustomActions) { null }.orEmpty().map { it.label }
            assertTrue("Go to channel" !in labels, tag)
        }

        runOnIdle { viewModel.setFilter(SearchFilter.Videos) }
        waitUntil { exists(videoTag) }
        focus(videoTag)
        holdOk()
        assertTrue(menuOpen())
        runOnIdle { viewModel.submit("dogs") }
        waitUntil { !menuOpen() }
    }

    /** AC-14 (Search, known ID): Go to channel opens the video's channel once. */
    @Test
    fun ac14GoToChannel() = runDesktopComposeUiTest(1920, 1080) {
        search()
        focus(videoTag)
        holdOk()
        press(Key.DirectionCenter)
        val video = (videoItem(1) as ContentItem.VideoItem).video
        assertEquals(listOf("channel:${video.channel.id!!.value}"), opened)
        assertTrue(!menuOpen())
    }

    /** AC-12 (Phone): long tap → sheet; tap → video. */
    @Test
    fun ac12PhoneLongTap() = runDesktopComposeUiTest(360, 640) {
        search(DeviceType.Phone, 360, 640)
        onNodeWithTag(videoTag).performTouchInput { longClick() }
        waitForIdle()
        assertTrue(menuOpen())
        assertTrue(opened.isEmpty())
        press(Key.Back)
        onNodeWithTag(videoTag).performTouchInput { click() }
        waitForIdle()
        assertEquals(listOf("video:${(videoItem(1) as ContentItem.VideoItem).video.id.value}"), opened)
    }

    /** AC-13 (Desktop): right-click (never the field's context menu) and Shift+F10 open the menu. */
    @Test
    fun ac13DesktopPointerAndKeyboard() = runDesktopComposeUiTest(1280, 800) {
        search(DeviceType.Desktop, 1280, 800)
        onNodeWithTag(videoTag).performMouseInput { rightClick() }
        waitForIdle()
        assertTrue(menuOpen())
        assertTrue(onAllNodes(hasText("Copy") or hasText("Paste")).fetchSemanticsNodes().isEmpty())
        press(Key.Escape)
        onNodeWithTag(videoTag).assertIsFocused()
        onRoot().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F10) } }
        waitForIdle()
        assertTrue(menuOpen())
    }

    private companion object {
        const val LongPress = 1_000L
    }
}
