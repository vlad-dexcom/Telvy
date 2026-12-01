package tv.telvy.feature.home

import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.focus.FocusGlowBleed
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.designsystem.theme.TelvyStrokes
import tv.telvy.core.designsystem.theme.darkTelvyColors
import tv.telvy.data.youtube.api.TrendingCategory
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
@Suppress("TooManyFunctions") // One test per acceptance criterion, plus helpers.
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
                    // No shell padding (designsystem-v2 §3.5a): Home takes the TV safe area as contentPadding.
                    HomeScreen(
                        viewModel,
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
     * row scrolled into view, show glow on all four sides when focused. §3.5a: the list fills the screen edge to edge
     * and the first row and card sit on the 48/27dp safe area (contentPadding, not an outer padding).
     */
    @Test
    fun ac37HomeRowEdgeCardsShowWholeGlow() = runDesktopComposeUiTest(WIDTH, HEIGHT) {
        home()
        val list = onNodeWithTag(HomeTags.LIST).getBoundsInRoot()
        assertEquals(DpRect(0.dp, 0.dp, WIDTH.dp, HEIGHT.dp), list, "list edge to edge")
        assertEquals(27.dp, onNodeWithTag(HomeTags.row(Live)).getBoundsInRoot().top, "first row at the top safe area")
        assertEquals(48.dp, onNodeWithTag(tag(1, "l")).getBoundsInRoot().left, "first card at the start safe area")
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

    private fun ComposeUiTest.title(category: tv.telvy.data.youtube.api.TrendingCategory): DpRect {
        val inRow = hasAnyAncestor(hasTestTag(HomeTags.row(category)))
        return onNode(hasText(categoryTitle(category)) and inRow, useUnmergedTree = true).getBoundsInRoot()
    }

    /**
     * cards-and-rows-restyle R4a (TV spacing audit, user rule): the header sits close to its cards (≈ 16dp from the
     * title to the card top) and the gap between rows (last card to the next title) is clearly larger, ≥ 2× it.
     */
    @Test
    fun r4aHeaderGapIsSmallerThanTheGroupGap() = runDesktopComposeUiTest(WIDTH, HEIGHT) {
        home()
        val live = onNodeWithTag(tag(1, "l")).getBoundsInRoot()
        val music = onNodeWithTag(tag(1, "m")).getBoundsInRoot()
        val header = live.top - title(Live).bottom
        val headerMusic = music.top - title(Music).bottom
        val group = title(Music).top - live.bottom
        assertTrue(header in 12.dp..20.dp, "header → cards $header")
        assertEquals(header, headerMusic, "same rhythm in every row")
        assertTrue(group >= 36.dp, "last card → next title $group")
        assertTrue(group >= header * 2, "group gap $group vs header gap $header")
    }

    /**
     * designsystem-v2 §3.5a P1 (TV pivot): a focused card is pinned at the 48dp start safe area, and a focused row is
     * pinned with its header at the 27dp top safe area, so focus never stops flush with the screen edge.
     */
    @Test
    fun pivotPinsTheFocusedCardAndRow() = runDesktopComposeUiTest(WIDTH, HEIGHT) {
        // Enough cards and rows that neither scroller is clamped at its end.
        source.first[Live] = page(1..12, "l")
        source.first[TrendingCategory.MoviesAndTrailers] = page(1..5, "t")
        source.first[TrendingCategory.Podcasts] = page(1..5, "p")
        home()
        repeat(2) { press(Key.DirectionRight) }
        onNodeWithTag(tag(3, "l")).assertIsFocused()
        assertEquals(48f, onNodeWithTag(tag(3, "l")).getBoundsInRoot().left.value, 0.5f, "card pinned at start")
        assertTrue(onNodeWithTag(tag(2, "l")).getBoundsInRoot().right < 48.dp, "previous card scrolled out")
        press(Key.DirectionDown)
        onNodeWithTag(tag(1, "m")).assertIsFocused()
        val music = onNodeWithTag(HomeTags.row(Music)).getBoundsInRoot()
        assertEquals(27f, music.top.value, 0.5f, "row pinned at the top safe area")
        assertTrue(onNodeWithTag(HomeTags.row(Live)).getBoundsInRoot().bottom <= 0.dp, "previous row scrolled out")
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
