package tv.telvy.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.AdaptiveInfo
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.component.TelvyCard
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.designsystem.theme.darkTelvyColors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** designsystem-v2 AC-20, AC-26, AC-27: focus rings in ContentRow / ContentGrid are not clipped and move nothing. */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion, plus helpers.
class FocusBleedTest {
    private val ring = darkTelvyColors().focusRing
    private fun items(n: Int) =
        PagedList((0 until n).map { "c$it" }, isLoading = false, error = null, endReached = true)

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.bounds(tag: String): DpRect = onNodeWithTag(tag).getBoundsInRoot()

    private fun ComposeUiTest.row(count: Int, recompositions: MutableMap<String, Int>? = null) {
        setContent {
            Box(Modifier.requiredSize(1000.dp, 500.dp)) {
                TelvyRoot(deviceType = DeviceType.Tv) {
                    focusManager = LocalFocusManager.current
                    Column(Modifier.padding(24.dp).testTag("row")) {
                        ContentRow(
                            "Row",
                            items(count),
                            key = { it },
                            onLoadMore = {},
                            onRetry = {},
                            contentPadding = PaddingValues(),
                        ) { item ->
                            TelvyCard(onClick = {}, modifier = Modifier.fillMaxWidth().height(120.dp).testTag(item)) {
                                SideEffect { recompositions?.merge(item, 1, Int::plus) }
                                BasicText(item)
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.grid() {
        setContent {
            Box(Modifier.requiredSize(1000.dp, 600.dp)) {
                TelvyRoot(deviceType = DeviceType.Tv) {
                    ContentGrid(
                        items(12),
                        key = { it },
                        onLoadMore = {},
                        onRetry = {},
                        modifier = Modifier.padding(24.dp).testTag("grid"),
                        contentPadding = PaddingValues(),
                    ) {
                        TelvyCard(onClick = {}, modifier = Modifier.fillMaxWidth().height(120.dp).testTag(it)) {
                            BasicText(it)
                        }
                    }
                }
            }
        }
        waitForIdle()
    }

    private var focusManager: FocusManager? = null

    /**
     * designsystem-v2 AC-26: the first card, every card scrolled into view by D-pad and the last reachable card of a
     * ContentRow show the ring on all four sides; card x positions are those of v1.
     */
    @Test
    fun ac26RowEdgeCardsShowWholeRing() = runComposeUiTest {
        row(6)
        val rowLeft = bounds("row").left
        val info = AdaptiveInfo.of(DeviceType.Tv, 1000.dp, 500.dp)
        // Positions without focusBleed: card i at the row's left + i × (card width + gutter); the gutter replaced
        // v1's spacing.m in cards-and-rows-restyle (R1, AC-13).
        for (i in 0 until 3) {
            assertEquals(
                (rowLeft + (info.minCardWidth + info.gutter) * i).value,
                bounds("c$i").left.value,
                0.5f,
                "c$i x"
            )
        }
        val top = bounds("c0").top
        onNodeWithTag("c0").requestFocus()
        waitForIdle()
        assertTrue(ringSides("c0").all, "first card: ${ringSides("c0")}")
        assertEquals(rowLeft, bounds("c0").left, "focusing the first card scrolls nothing")
        // Every card scrolled into view by D-pad (the request is grown by FocusBleed), up to the last one.
        for (i in 1..5) {
            press(Key.DirectionRight)
            onNodeWithTag("c$i").assertIsFocused()
            assertTrue(ringSides("c$i").all, "card $i: ${ringSides("c$i")}")
        }
        assertEquals(top, bounds("c5").top)
    }

    /** designsystem-v2 AC-26: the first ContentGrid item shows the ring on all four sides; positions are v1's. */
    @Test
    fun ac26GridFirstItemShowsWholeRing() = runComposeUiTest {
        grid()
        val grid = bounds("grid")
        assertEquals(grid.left, bounds("c0").left)
        assertEquals(grid.top.value, bounds("c0").top.value, 0.5f)
        onNodeWithTag("c0").requestFocus()
        waitForIdle()
        assertTrue(ringSides("c0").all, "first grid item: ${ringSides("c0")}")
        assertEquals(grid.top.value, bounds("c0").top.value, 0.5f, "focusing the first item scrolls nothing")
    }

    /** designsystem-v2 AC-27: a focused item's drawn extent (bounds + FocusBleed) never reaches a neighbour. */
    @Test
    fun ac27NoOverlapInRowAndGrid() {
        runComposeUiTest {
            row(6)
            val focused = bounds("c1").grow()
            listOf("c0", "c2").forEach { assertFalse(focused.overlaps(bounds(it).toRect()), "row: c1 vs $it") }
        }
        runComposeUiTest {
            grid()
            val focused = bounds("c0").grow()
            val columns = (1 until 12).first { bounds("c$it").top > bounds("c0").top }
            listOf("c1", "c$columns").forEach { assertFalse(focused.overlaps(bounds(it).toRect()), "grid: c0 vs $it") }
        }
    }

    /**
     * designsystem-v2 AC-20: focusing and unfocusing cards of a ContentRow recomposes no card content and leaves
     * getBoundsInRoot() of every item unchanged (the focus animation is draw-phase only).
     */
    @Test
    fun ac20FocusIsDrawPhaseOnly() = runComposeUiTest {
        val recompositions = mutableMapOf<String, Int>()
        row(3, recompositions)
        val before = recompositions.toMap()
        val boundsBefore = (0 until 3).map { bounds("c$it") }
        onNodeWithTag("c0").requestFocus()
        waitForIdle()
        press(Key.DirectionRight)
        onNodeWithTag("c1").assertIsFocused()
        runOnIdle { focusManager?.clearFocus() }
        waitForIdle()
        assertEquals(before, recompositions.toMap(), "card content recompositions")
        assertEquals(boundsBefore, (0 until 3).map { bounds("c$it") }, "item bounds")
    }

    private class Sides(val top: Boolean, val bottom: Boolean, val left: Boolean, val right: Boolean) {
        val all get() = top && bottom && left && right
        override fun toString() = "top=$top bottom=$bottom left=$left right=$right"
    }

    /** Whether `focusRing` pixels lie within FocusBleed outside the middle of each side of [tag] (whole window). */
    private fun ComposeUiTest.ringSides(tag: String): Sides {
        val map = onRoot().captureToImage().toPixelMap()
        val root = onRoot().getBoundsInRoot()
        val scale = map.width / (root.right - root.left).value
        val b = bounds(tag)
        fun px(v: androidx.compose.ui.unit.Dp) = (v.value * scale).toInt()
        val l = px(b.left)
        val t = px(b.top)
        val r = px(b.right)
        val bo = px(b.bottom)
        val band = px(FocusBleed)
        val cx = (l + r) / 2
        val cy = (t + bo) / 2
        fun any(points: List<Pair<Int, Int>>) =
            points.any { (x, y) -> x in 0 until map.width && y in 0 until map.height && map[x, y] == ring }
        return Sides(
            top = any((1..band).map { cx to t - it }),
            bottom = any((0 until band).map { cx to bo + it }),
            left = any((1..band).map { l - it to cy }),
            right = any((0 until band).map { r + it to cy }),
        )
    }

    private fun DpRect.grow(): Rect = toRect().inflate(FocusBleed.value)

    private fun DpRect.toRect(): Rect = Rect(left.value, top.value, right.value, bottom.value)
}
