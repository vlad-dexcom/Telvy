@file:OptIn(ExperimentalTestApi::class)

package tv.telvy.feature.channel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.ui.LocalRowProbe
import tv.telvy.core.ui.RowCompositionProbe
import tv.telvy.data.youtube.api.ChannelTab
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** screens-restyle §3.7 / AC-34a: the Channel header collapses into a compact bar above the pinned tabs. */
@Suppress("TooManyFunctions") // Shared bounds helpers plus one test per behaviour.
class ChannelCollapsingHeaderTest {
    private val previous = Locale.getDefault()
    private val source = FakeYouTubeSource().apply {
        val banner = Thumbnail("https://yt3.googleusercontent.com/b", 2560, 424)
        channelResult = AppResult.Success(ChannelFixtures.details().copy(banners = listOf(banner)))
        channelTabResult = AppResult.Success(Page(ChannelFixtures.videos(0..59), next = null))
    }
    private val probe = RowCompositionProbe()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private fun content(window: TestWindow): @Composable () -> Unit {
        val viewModel = ChannelViewModel(ChannelFixtures.details().channel.id, source)
        return {
            Window(window) {
                CompositionLocalProvider(LocalRowProbe provides probe) {
                    ChannelScreen(viewModel, onOpenVideo = {}, onOpenPlaylist = {})
                }
            }
        }
    }

    private fun ComposeUiTest.bounds(tag: String): DpRect = onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()

    private fun ComposeUiTest.card(n: Int): DpRect = onNode(hasText("Video $n")).getBoundsInRoot()

    private fun ComposeUiTest.focusedCard(): DpRect = onNode(
        isFocused() and hasAnyAncestor(hasTestTag(ChannelTags.grid(ChannelTab.Videos))),
    ).getBoundsInRoot()

    private fun ComposeUiTest.assertExpanded(top: Dp = 27.dp) {
        val header = bounds(ChannelTags.Header)
        assertEquals(top, header.top, "header at the safe-area top")
        assertEquals(bounds(ChannelTags.Chrome).bottom, bounds(ChannelTags.Tabs).bottom, "tabs below the header")
        assertEquals(header.bottom + 16.dp, bounds(ChannelTags.Tabs).top)
    }

    /** A line of cards: every card fully inside the window and below the chrome (glow may pass under it). */
    private fun ComposeUiTest.assertUnclipped(cards: IntRange, window: TestWindow) {
        val chromeBottom = bounds(ChannelTags.Chrome).bottom
        cards.forEach {
            val card = card(it)
            assertTrue(card.top >= chromeBottom, "Video $it top ${card.top} under the chrome ($chromeBottom)")
            assertTrue(card.bottom <= window.height.dp, "Video $it bottom ${card.bottom} clipped")
        }
    }

    /** TV: focus in line 2 collapses the header to the tabs' bar, two lines fully visible; Up to the tabs expands. */
    @Test
    fun tvCollapsesWhileFocusIsInTheGrid() = windowTest(TestWindow.Tv) {
        setContent(content(TestWindow.Tv))
        awaitNode(hasText("Video 0"))
        onNodeWithTag(ChannelTags.tab(ChannelTab.Videos)).assertIsFocused()
        assertExpanded()
        val columns = (0..59).takeWhile {
            onAllNodes(hasText("Video $it")).fetchSemanticsNodes().isNotEmpty() && card(it).top == card(0).top
        }.size
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        assertEquals(card(columns), focusedCard(), "focus in line 2")
        val tabs = bounds(ChannelTags.Tabs)
        assertEquals(tabs.height, bounds(ChannelTags.Chrome).height, "collapsed to the bar")
        assertEquals(bounds(ChannelTags.Chrome).top, tabs.top)
        onNodeWithTag(ChannelTags.CompactBar, useUnmergedTree = true).assertIsDisplayed()
        assertTrue(bounds(ChannelTags.CompactBar).right <= tabs.left, "compact bar beside the tabs")
        assertUnclipped(columns until 3 * columns, TestWindow.Tv)
        press(Key.DirectionUp)
        press(Key.DirectionUp)
        onNodeWithTag(ChannelTags.tab(ChannelTab.Videos)).assertIsFocused()
        assertExpanded()
    }

    /**
     * TV at the real 1080p size (960×540dp at density 2, minus the 72dp rail): the expanded header left only a clipped
     * line; with focus in the grid the focused line is fully visible under the bar and the next line's thumbnails show.
     */
    @Test
    fun tvRealSizeFocusedLineIsNotClipped() = windowTest(TestWindow.TvReal) {
        setContent(content(TestWindow.TvReal))
        awaitNode(hasText("Video 0"))
        assertExpanded()
        press(Key.DirectionDown)
        assertEquals(card(0), focusedCard())
        assertEquals(bounds(ChannelTags.Tabs).height, bounds(ChannelTags.Chrome).height)
        assertUnclipped(0..2, TestWindow.TvReal)
        val next = card(3)
        val thumbnail = (next.right - next.left) * 9 / 16
        assertTrue(next.top + thumbnail <= TestWindow.TvReal.height.dp, "next line's thumbnails visible")
        press(Key.DirectionDown)
        assertEquals(card(3), focusedCard())
        assertUnclipped(3..5, TestWindow.TvReal)
    }

    /** The collapse animates the chrome's height in layout only: cards already composed never recompose. */
    @Test
    fun collapseDoesNotRecomposeCards() = windowTest(TestWindow.Tv) {
        setContent(content(TestWindow.Tv))
        awaitNode(hasText("Video 0"))
        val expanded = bounds(ChannelTags.Chrome).height
        mainClock.autoAdvance = false
        onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        mainClock.advanceTimeByFrame()
        val before = probe.cards.toMap()
        val containers = listOf(ProbeContent, probeGrid(ChannelTab.Videos))
        val containersBefore = containers.associateWith { probe.rows[it] }
        assertTrue(containersBefore.values.all { it != null }, "probed: $containersBefore")
        val heights = mutableListOf<Dp>()
        repeat(FRAMES) {
            mainClock.advanceTimeByFrame()
            heights += bounds(ChannelTags.Chrome).height
        }
        mainClock.autoAdvance = true
        waitForIdle()
        val collapsed = bounds(ChannelTags.Tabs).height
        assertEquals(collapsed, bounds(ChannelTags.Chrome).height)
        assertTrue(heights.any { it < expanded && it > collapsed }, "animated through intermediate heights: $heights")
        before.forEach { (id, count) -> assertEquals(count, probe.cards[id], "card $id recomposed") }
        // A composition-time read of the fraction would recompose these on every frame even when the cards skip.
        assertEquals(containersBefore, containers.associateWith { probe.rows[it] }, "ChannelContent/TabGrid recomposed")
    }

    /** Phone: swiping the grid up collapses the header into the compact bar above the pinned tabs; down expands. */
    @Test
    fun phoneCollapsesOnScroll() = windowTest(TestWindow.Phone) {
        setContent(content(TestWindow.Phone))
        awaitNode(hasText("Video 0"))
        assertExpanded(top = 0.dp)
        val grid = hasTestTag(ChannelTags.grid(ChannelTab.Videos))
        onNode(grid).performTouchInput { swipeUp() }
        waitForIdle()
        assertTrue(bounds(ChannelTags.Header).bottom <= bounds(ChannelTags.Chrome).top, "header slid out")
        val bar = bounds(ChannelTags.CompactBar)
        val tabs = bounds(ChannelTags.Tabs)
        assertEquals(bar.height + 8.dp + tabs.height, bounds(ChannelTags.Chrome).height, "collapsed: bar over tabs")
        assertEquals(bounds(ChannelTags.Chrome).top, bar.top)
        onNodeWithTag(ChannelTags.Tabs).assertIsDisplayed()
        repeat(SWIPES) { onNode(grid).performTouchInput { swipeDown() } }
        waitForIdle()
        assertExpanded(top = 0.dp)
    }

    private companion object {
        const val FRAMES = 30
        const val SWIPES = 6
    }
}
