package tv.telvy.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.component.TelvyCard
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.FocusGlowBleed
import tv.telvy.core.designsystem.theme.TelvyStrokes
import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.ui.component.TelvyActionRow
import tv.telvy.core.ui.component.TelvyTabs
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * designsystem-v2 §3.7.1 focus glow in `:core:ui`: who glows (AC-34) and that rows and grids neither cut the glow
 * nor let it reach another card (AC-37). TV window at density 1, Remote mode (TelvyRoot's TV default).
 */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion, plus helpers.
class FocusGlowContainersTest {
    private val background = Colors.background
    private val probe = (TelvyStrokes().focusGlow - 4.dp)
    private val channel = Channel(ChannelId("UC" + "c".repeat(22)), "Blender", emptyList(), subscriberCount = 12_345)
    private val playlist = Playlist(PlaylistId("PL" + "p".repeat(16)), "Mix", ChannelRef(channel.id, "Blender"), 12)

    private fun ComposeUiTest.capture(): PixelMap = onRoot().captureToImage().toPixelMap()

    private fun ComposeUiTest.bounds(tag: String): DpRect = onNodeWithTag(tag).bounds()

    private fun ComposeUiTest.focus(tag: String) {
        onNodeWithTag(tag).requestFocus()
        onNodeWithTag(tag).assertIsFocused()
        waitForIdle()
    }

    /** Whether any pixel farther than [band] from [b] differs between [a] and [c] (density 1). */
    private fun changedOutside(a: PixelMap, c: PixelMap, b: DpRect, band: Dp): Boolean {
        val l = (b.left - band).value.toInt()
        val t = (b.top - band).value.toInt()
        val r = (b.right + band).value.toInt()
        val bo = (b.bottom + band).value.toInt()
        for (y in 0 until a.height) {
            for (x in 0 until a.width) {
                if (x in l until r && y in t until bo) continue
                if (a[x, y] != c[x, y]) return true
            }
        }
        return false
    }

    private class Sides(val top: Boolean, val bottom: Boolean, val left: Boolean, val right: Boolean) {
        val all get() = top && bottom && left && right
        override fun toString() = "top=$top bottom=$bottom left=$left right=$right"
    }

    /** Glow (vermilion-tinted background) at [probe] outside the middle of each side of [tag]. */
    private fun ComposeUiTest.glowSides(tag: String): Sides {
        val map = capture()
        val b = bounds(tag)
        val cx = ((b.left + b.right) / 2).value.toInt()
        val cy = ((b.top + b.bottom) / 2).value.toInt()
        fun glow(x: Int, y: Int): Boolean {
            if (x !in 0 until map.width || y !in 0 until map.height) return false
            val p = map[x, y]
            return p.red > background.red + MIN_TINT && p.blue <= background.blue + MIN_TINT
        }
        val d = probe.value.toInt()
        return Sides(
            top = glow(cx, b.top.value.toInt() - d),
            bottom = glow(cx, b.bottom.value.toInt() + d - 1),
            left = glow(b.left.value.toInt() - d, cy),
            right = glow(b.right.value.toInt() + d - 1, cy),
        )
    }

    // --- AC-34: who glows ---

    private fun glows(
        content: @Composable () -> Unit,
        focusOn: ComposeUiTest.() -> Unit = { focus(TARGET) },
    ): Boolean {
        var result = false
        runComposeUiTest {
            screen(DeviceType.Tv, 1000.dp, 600.dp) {
                Box(Modifier.padding(100.dp)) { content() }
            }
            val before = capture()
            focusOn()
            result = changedOutside(before, capture(), onNode(isFocused()).bounds(), RingBand)
        }
        return result
    }

    /** designsystem-v2 AC-34: VideoCard, ChannelCard, PlaylistCard and the TV "All" tile glow when focused. */
    @Test
    fun ac34CardsGlow() {
        val card = Modifier.width(240.dp).testTag(TARGET)
        assertTrue(glows({ VideoCard(restyleVideo(), onClick = {}, modifier = card) }), "VideoCard")
        assertTrue(glows({ ChannelCard(channel, onClick = {}, modifier = card) }), "ChannelCard")
        assertTrue(glows({ PlaylistCard(playlist, onClick = {}, modifier = card) }), "PlaylistCard")
        val allTile = glows(
            {
                ContentRow("Row", pagedOf(1), key = { it.id }, onLoadMore = {}, onRetry = {}, onShowAll = {}) {
                    VideoCard(it, onClick = {}, modifier = Modifier.testTag(TARGET))
                }
            },
        ) {
            focus(TARGET)
            press(Key.DirectionRight)
        }
        assertTrue(allTile, "the All tile")
    }

    /**
     * designsystem-v2 AC-34: a TelvyRow (settings row), a tab and an icon action (the section-header action is not
     * shown on TV; its IconButton look is the same `focusHighlight` without glow) draw nothing outside the ring band.
     */
    @Test
    fun ac34RowsTabsAndActionsDoNotGlow() {
        val control = glows({ VideoCard(restyleVideo(), {}, Modifier.width(240.dp).testTag(TARGET)) })
        assertTrue(control, "control: a card glows in the same setup")
        assertFalse(
            glows({ TelvyActionRow("Clear history", onClick = {}, modifier = Modifier.testTag(TARGET)) }),
            "settings row",
        )
        assertFalse(
            glows({
                TelvyTabs(
                    listOf("Videos", "Shorts"),
                    selected = "Shorts",
                    onSelect = {},
                    label = { it },
                    tabModifier = { if (it == "Shorts") Modifier.testTag(TARGET) else Modifier },
                )
            }),
            "tab",
        )
        assertFalse(
            glows({
                SectionHeader("Row", Modifier.width(600.dp))
                TelvyIconButton(
                    TelvyIcon.ChevronRight,
                    "All",
                    onClick = {},
                    modifier = Modifier.testTag(TARGET),
                )
            }),
            "icon action",
        )
    }

    // --- AC-37: no clipping, no overlap ---

    private fun ComposeUiTest.row(count: Int) = screen(DeviceType.Tv, 1000.dp, 500.dp) {
        Column(Modifier.padding(24.dp).testTag("row")) {
            ContentRow("R", pagedOf(count), key = { it.id }, onLoadMore = {}, onRetry = {}) {
                TelvyCard(onClick = {}, modifier = Modifier.fillMaxWidth().height(120.dp).testTag(it.id.value)) {
                    BasicText(it.title)
                }
            }
        }
    }

    private fun id(n: Int) = restyleVideo(n).id.value

    /**
     * designsystem-v2 AC-37: in a ContentRow the first and the last reachable card show glow at
     * strokes.focusGlow − 4dp outside all four sides (not cut by the row on either axis).
     */
    @Test
    fun ac37RowEdgeCardsShowWholeGlow() = runComposeUiTest {
        row(5)
        focus(id(0))
        assertTrue(glowSides(id(0)).all, "first card: ${glowSides(id(0))}")
        repeat(4) { press(Key.DirectionRight) }
        onNodeWithTag(id(4)).assertIsFocused()
        assertTrue(glowSides(id(4)).all, "last card: ${glowSides(id(4))}")
    }

    /** designsystem-v2 AC-37: the first ContentGrid item shows glow at strokes.focusGlow − 4dp on all four sides. */
    @Test
    fun ac37GridFirstItemShowsWholeGlow() = runComposeUiTest {
        screen(DeviceType.Tv, 1000.dp, 600.dp) {
            ContentGrid(
                pagedOf(12),
                key = { it.id },
                onLoadMore = {},
                onRetry = {},
                modifier = Modifier.padding(48.dp).testTag("grid"),
                // The pane-edge case: no safe area inside the grid, the glow drawn past its bounds (focusBleed).
                contentPadding = PaddingValues(),
            ) {
                TelvyCard(onClick = {}, modifier = Modifier.height(120.dp).testTag(it.id.value)) { BasicText(it.title) }
            }
        }
        val grid = bounds("grid")
        val first = bounds(id(0))
        assertEquals(grid.left.value, first.left.value, 0.5f, "x unchanged")
        assertEquals(grid.top.value, first.top.value, 0.5f, "y unchanged")
        focus(id(0))
        assertTrue(glowSides(id(0)).all, "first grid item: ${glowSides(id(0))}")
        // Glow extent of the focused item reaches neither the next item in the row nor the one below.
        val extent = first.toRect().inflate(FocusGlowBleed.value)
        val columns = (1 until 12).first { bounds(id(it)).top > first.top }
        listOf(1, columns).forEach { assertFalse(extent.overlaps(bounds(id(it)).toRect()), "grid: c0 vs c$it") }
    }

    /** designsystem-v2 AC-37: a focused row card's glow extent reaches no neighbour; no item gets a zIndex. */
    @Test
    fun ac37NoOverlapAndNoZIndex() {
        runComposeUiTest {
            row(4)
            val extent = bounds(id(1)).toRect().inflate(FocusGlowBleed.value)
            listOf(0, 2).forEach { assertFalse(extent.overlaps(bounds(id(it)).toRect()), "row: c1 vs c$it") }
        }
        val source = File("src/commonMain/kotlin/tv/telvy/core/ui/Collections.kt").readText()
        assertFalse("zIndex" in source, "no zIndex on row/grid items")
    }

    private fun DpRect.toRect(): Rect = Rect(left.value, top.value, right.value, bottom.value)

    private companion object {
        const val TARGET = "target"
        const val MIN_TINT = 4f / 255f

        /** FocusBleed plus 2dp for the ring's anti-aliased edge at rounded corners. */
        val RingBand = FocusBleed + 2.dp
    }
}
