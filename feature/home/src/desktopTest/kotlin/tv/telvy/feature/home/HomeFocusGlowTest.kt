package tv.telvy.feature.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.focus.FocusGlowBleed
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.designsystem.theme.TelvyStrokes
import tv.telvy.core.designsystem.theme.darkTelvyColors
import tv.telvy.data.youtube.api.TrendingCategory.Gaming
import tv.telvy.data.youtube.api.TrendingCategory.Live
import tv.telvy.data.youtube.api.TrendingCategory.Music
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * designsystem-v2 AC-37 on the Home layout (TV, Remote): the focus glow of edge cards in the first and a middle
 * ContentRow of the Home LazyColumn is cut neither by the row nor by the column, and stacked rows leave room for it.
 */
@OptIn(ExperimentalTestApi::class)
class HomeFocusGlowTest {
    private val previous = Locale.getDefault()
    private val background = darkTelvyColors().background
    private val probe = (TelvyStrokes().focusGlow - 4.dp).value.toInt()
    private val source = TrendingSource().apply {
        first[Live] = page(1..5, "l")
        first[Music] = page(1..5, "m")
        first[Gaming] = page(1..5, "g")
    }

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private fun ComposeUiTest.home() {
        val viewModel = HomeViewModel(source, auth = { TestAuthRepository() }, youtube = { error("guest") })
        setContent {
            Box(Modifier.requiredSize(WIDTH.dp, HEIGHT.dp)) {
                TelvyRoot(deviceType = DeviceType.Tv) {
                    HomeScreen(
                        viewModel,
                        // The app shell's TV overscan around the screen.
                        modifier = Modifier.padding(48.dp),
                        onOpenVideo = {},
                        onOpenChannel = {},
                        onOpenPlaylist = {},
                        onSignIn = {},
                    )
                }
            }
        }
        waitUntil { onAllNodes(hasTestTag(tag(1, "l"))).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
    }

    private fun tag(n: Int, prefix: String) = HomeTags.card(video(n, prefix).id)

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    /** Glow (vermilion-tinted background) at strokes.focusGlow − 4dp outside the middle of each side. */
    private fun ComposeUiTest.glowSides(tag: String): List<Boolean> {
        val map = onRoot().captureToImage().toPixelMap()
        val root = onRoot().getBoundsInRoot()
        val scale = map.width / (root.right - root.left).value
        val b = onNodeWithTag(tag).getBoundsInRoot()
        fun px(v: Float) = (v * scale).toInt()
        val d = px(probe.toFloat())
        val l = px(b.left.value)
        val t = px(b.top.value)
        val r = px(b.right.value)
        val bo = px(b.bottom.value)
        fun glow(x: Int, y: Int): Boolean {
            if (x !in 0 until map.width || y !in 0 until map.height) return false
            val p = map[x, y]
            return p.red > background.red + MIN_TINT && p.blue <= background.blue + MIN_TINT
        }
        return listOf(
            glow((l + r) / 2, t - d),
            glow((l + r) / 2, bo + d - 1),
            glow(l - d, (t + bo) / 2),
            glow(r + d - 1, (t + bo) / 2),
        )
    }

    private val allSides = listOf(true, true, true, true)

    /**
     * designsystem-v2 AC-37: the first and the last card of the first row and of a middle row, and a card of the last
     * row scrolled into view, show glow on all four sides when focused; the first row and card keep their positions
     * (AC-26).
     */
    @Test
    fun ac37HomeRowEdgeCardsShowWholeGlow() = runDesktopComposeUiTest(WIDTH, HEIGHT) {
        home()
        val list = onNodeWithTag(HomeTags.LIST).getBoundsInRoot()
        assertEquals(list.top, onNodeWithTag(HomeTags.row(Live)).getBoundsInRoot().top, "first row y unchanged")
        assertEquals(list.left, onNodeWithTag(tag(1, "l")).getBoundsInRoot().left, "first card x unchanged")
        onNodeWithTag(tag(1, "l")).assertIsFocused()
        assertEquals(allSides, glowSides(tag(1, "l")), "first row, first card")
        repeat(4) { press(Key.DirectionRight) }
        onNodeWithTag(tag(5, "l")).assertIsFocused()
        assertEquals(allSides, glowSides(tag(5, "l")), "first row, last card")
        repeat(4) { press(Key.DirectionLeft) }
        press(Key.DirectionDown)
        onNodeWithTag(tag(1, "m")).assertIsFocused()
        assertEquals(allSides, glowSides(tag(1, "m")), "middle row, first card")
        repeat(4) { press(Key.DirectionRight) }
        onNodeWithTag(tag(5, "m")).assertIsFocused()
        assertEquals(allSides, glowSides(tag(5, "m")), "middle row, last card")
        repeat(4) { press(Key.DirectionLeft) }
        press(Key.DirectionDown)
        onNodeWithTag(tag(1, "g")).assertIsFocused()
        assertEquals(allSides, glowSides(tag(1, "g")), "last row (scrolled into view), first card")
    }

    /** designsystem-v2 AC-37 (review): the vertical gap between the cards of stacked Home rows is ≥ FocusGlowBleed. */
    @Test
    fun ac37StackedRowsLeaveRoomForTheGlow() = runDesktopComposeUiTest(WIDTH, HEIGHT) {
        home()
        val upper = onNodeWithTag(tag(1, "l")).getBoundsInRoot()
        val lower = onNodeWithTag(tag(1, "m")).getBoundsInRoot()
        val gap = lower.top - upper.bottom
        assertTrue(gap >= FocusGlowBleed, "gap between stacked rows: $gap")
    }

    /**
     * designsystem-v2 AC-37 (header): the glow extent of a focused card (unscaled bounds + FocusGlowBleed) does not
     * reach its row's title, with at least 8dp to spare (§3.7.1, cards-and-rows-restyle R4a).
     */
    @Test
    fun ac37GlowClearsTheRowHeader() = runDesktopComposeUiTest(WIDTH, HEIGHT) {
        home()
        listOf(Live to tag(1, "l"), Music to tag(1, "m")).forEach { (category, card) ->
            val inRow = hasAnyAncestor(hasTestTag(HomeTags.row(category)))
            val title = onNode(hasText(categoryTitle(category)) and inRow, useUnmergedTree = true).getBoundsInRoot()
            val cardTop = onNodeWithTag(card).getBoundsInRoot().top
            val gap = cardTop - title.bottom
            assertTrue(gap >= FocusGlowBleed + 8.dp, "$category: title to card top $gap < FocusGlowBleed + 8dp")
        }
    }

    private fun categoryTitle(category: tv.telvy.data.youtube.api.TrendingCategory) = when (category) {
        Live -> "Live"
        Music -> "Music"
        else -> error("unused")
    }

    private companion object {
        const val WIDTH = 1280
        const val HEIGHT = 720
        const val MIN_TINT = 4f / 255f
    }
}
