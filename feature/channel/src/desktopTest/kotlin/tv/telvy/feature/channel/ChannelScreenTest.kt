@file:OptIn(ExperimentalTestApi::class)

package tv.telvy.feature.channel

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.ChannelTab
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@Suppress("TooManyFunctions") // One test per acceptance criterion and device.
class ChannelScreenTest {
    private val previous = Locale.getDefault()
    private val source = FakeYouTubeSource().apply {
        channelResult = AppResult.Success(ChannelFixtures.details())
        channelTabResult = AppResult.Success(Page(ChannelFixtures.videos(0..29), next = null))
    }
    private val openedVideos = mutableListOf<VideoId>()
    private val openedPlaylists = mutableListOf<PlaylistId>()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private fun content(window: TestWindow): @androidx.compose.runtime.Composable () -> Unit {
        val viewModel = ChannelViewModel(ChannelFixtures.details().channel.id, source)
        return {
            Window(window) {
                ChannelScreen(
                    viewModel,
                    onOpenVideo = { openedVideos += it },
                    onOpenPlaylist = { openedPlaylists += it },
                )
            }
        }
    }

    private fun card(title: String): SemanticsMatcher = hasText(title)

    /**
     * AC-44 (TV): tab chips are a focus group with initial focus on the selected tab; Down enters the grid
     * (screens-restyle AC-32/AC-37 with TelvyTabs).
     */
    @Test
    fun ac44TvTabChipsFocus() = windowTest(TestWindow.Tv) {
        setContent(content(TestWindow.Tv))
        awaitNode(card("Video 0"))
        onNodeWithTag(ChannelTags.tab(ChannelTab.Videos)).assertIsFocused().assertIsSelected()
        press(Key.DirectionRight)
        onNodeWithTag(ChannelTags.tab(ChannelTab.Shorts)).assertIsFocused()
        press(Key.DirectionRight)
        onNodeWithTag(ChannelTags.tab(ChannelTab.Playlists)).assertIsFocused()
        press(Key.DirectionLeft)
        press(Key.Enter)
        onNodeWithTag(ChannelTags.tab(ChannelTab.Shorts)).assertIsSelected()
        awaitTag(ChannelTags.grid(ChannelTab.Shorts))
        press(Key.DirectionDown)
        val focusedInGrid = isFocused() and hasAnyAncestor(hasTestTag(ChannelTags.grid(ChannelTab.Shorts)))
        assertEquals(1, onAllNodes(focusedInGrid).fetchSemanticsNodes().size)
    }

    /** AC-44: switching tabs keeps each tab's scroll position (screens-restyle AC-32/AC-37). */
    @Test
    fun ac44SwitchingTabsKeepsScrollPosition() = windowTest(TestWindow.Tv) {
        setContent(content(TestWindow.Tv))
        awaitNode(card("Video 0"))
        onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag(ChannelTags.grid(ChannelTab.Videos))))
            .performScrollToIndex(25)
        waitForIdle()
        onNode(card("Video 25")).assertIsDisplayed()
        // With 224dp TV cards the 30 videos fit in few lines, so the grid may stop short of index 25 at its top: the
        // scroll position is compared directly.
        val scrolled = onNode(card("Video 25")).getBoundsInRoot()
        source.channelTabResult = AppResult.Success(Page(ChannelFixtures.videos(100..129), next = null))
        onNodeWithTag(ChannelTags.tab(ChannelTab.Shorts)).performClick()
        awaitNode(card("Video 100"))
        onNodeWithTag(ChannelTags.tab(ChannelTab.Videos)).performClick()
        awaitNode(card("Video 25"))
        onNode(card("Video 25")).assertIsDisplayed()
        assertEquals(scrolled, onNode(card("Video 25")).getBoundsInRoot(), "Videos tab scrolled back to top")
        onNodeWithTag(ChannelTags.tab(ChannelTab.Shorts)).performClick()
        awaitNode(card("Video 100"))
        onNode(card("Video 100")).assertIsDisplayed()
    }

    /**
     * AC-44: video and Shorts items open the video (player on TV via the app), playlist items open the playlist
     * (screens-restyle AC-37).
     */
    @Test
    fun ac44GridItemsOpenVideoAndPlaylist() = windowTest(TestWindow.Tv) {
        setContent(content(TestWindow.Tv))
        awaitNode(card("Video 1"))
        onNode(card("Video 1")).performClick()
        source.channelTabResult = AppResult.Success(Page(ChannelFixtures.videos(200..201), next = null))
        onNodeWithTag(ChannelTags.tab(ChannelTab.Shorts)).performClick()
        awaitNode(card("Video 201"))
        onNode(card("Video 201")).performClick()
        source.channelTabResult = AppResult.Success(Page(listOf(ChannelFixtures.playlistItem), next = null))
        onNodeWithTag(ChannelTags.tab(ChannelTab.Playlists)).performClick()
        awaitNode(card("Sample list"))
        onNode(card("Sample list")).performClick()
        waitForIdle()
        assertEquals(listOf(ChannelFixtures.videoId(1), ChannelFixtures.videoId(201)), openedVideos)
        assertEquals(listOf(PlaylistId("PLsample")), openedPlaylists)
    }

    /**
     * AC-44: the header shows name, handle, subscribers, verified and description, and no subscribe control
     * (screens-restyle AC-37).
     */
    @Test
    fun ac44HeaderWithoutSubscribe() = windowTest(TestWindow.Desktop) {
        setContent(content(TestWindow.Desktop))
        awaitTag(ChannelTags.Header)
        listOf("Sample Channel", "@sample · 1M subscribers", "Verified", "About the sample channel").forEach {
            onNode(hasText(it) and hasAnyAncestor(hasTestTag(ChannelTags.Header))).assertIsDisplayed()
        }
        // "1M subscribers" is the count, not a control: only the exact action labels are checked.
        listOf("Subscribe", "Subscribed", "Unsubscribe").forEach { label ->
            assertTrue(onAllNodes(hasText(label, ignoreCase = true)).fetchSemanticsNodes().isEmpty(), label)
        }
    }

    /**
     * AC-43 (UI): a header failure shows the localized ErrorState with Retry, which reloads the channel
     * (screens-restyle AC-37).
     */
    @Test
    fun ac43HeaderFailureShowsErrorState() = windowTest(TestWindow.Desktop) {
        source.channelResult = AppResult.Failure(tv.telvy.core.common.AppError.Network("offline"))
        setContent(content(TestWindow.Desktop))
        awaitNode(hasText("Retry"))
        source.channelResult = AppResult.Success(ChannelFixtures.details())
        onNode(hasText("Retry")).performClick()
        awaitTag(ChannelTags.Header)
    }

    /** AC-49 (TV): header and chips stay above the grid, inside the overscan padding (screens-restyle AC-37/AC-38). */
    @Test
    fun ac49TvLayout() = windowTest(TestWindow.Tv) {
        setContent(content(TestWindow.Tv))
        awaitNode(card("Video 0"))
        val header = onNodeWithTag(ChannelTags.Header).getBoundsInRoot()
        val grid = onNodeWithTag(ChannelTags.grid(ChannelTab.Videos)).getBoundsInRoot()
        assertEquals(48.dp, header.left)
        assertEquals(27.dp, header.top)
        assertTrue(grid.top >= header.bottom)
        assertFalse(insideGrid(ChannelTags.Header))
    }

    /**
     * AC-49 (Phone compact): collapsing header — the header and the pinned tabs sit above the grid; scrolling collapses
     * the header (screens-restyle AC-37, §3.7; collapse in [ChannelCollapsingHeaderTest]).
     */
    @Test
    fun ac49PhoneLayout() = windowTest(TestWindow.Phone) {
        setContent(content(TestWindow.Phone))
        awaitNode(card("Video 0"))
        assertFalse(insideGrid(ChannelTags.Header))
        assertFalse(insideGrid(ChannelTags.Tabs))
        assertEquals(0.dp, onNodeWithTag(ChannelTags.Header).getBoundsInRoot().left)
        assertTrue(
            onNodeWithTag(ChannelTags.grid(ChannelTab.Videos)).getBoundsInRoot().top >=
                onNodeWithTag(ChannelTags.Tabs).getBoundsInRoot().bottom,
        )
    }

    /** AC-49 (Desktop): as TV, without overscan padding (screens-restyle AC-37). */
    @Test
    fun ac49DesktopLayout() = windowTest(TestWindow.Desktop) {
        setContent(content(TestWindow.Desktop))
        awaitNode(card("Video 0"))
        assertEquals(0.dp, onNodeWithTag(ChannelTags.Header).getBoundsInRoot().left)
        assertFalse(insideGrid(ChannelTags.Header))
        assertTrue(
            onNodeWithTag(ChannelTags.grid(ChannelTab.Videos)).getBoundsInRoot().top >=
                onNodeWithTag(ChannelTags.Tabs).getBoundsInRoot().bottom,
        )
    }

    private fun androidx.compose.ui.test.ComposeUiTest.insideGrid(tag: String): Boolean = onAllNodes(
        hasTestTag(tag) and hasAnyAncestor(hasTestTag(ChannelTags.grid(ChannelTab.Videos))),
    ).fetchSemanticsNodes().isNotEmpty()
}
