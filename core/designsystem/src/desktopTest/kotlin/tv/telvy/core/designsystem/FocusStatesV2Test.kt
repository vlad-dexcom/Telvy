package tv.telvy.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyCard
import tv.telvy.core.designsystem.component.TelvyChip
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.FocusMaxScaleGrowth
import tv.telvy.core.designsystem.focus.focusHighlight
import tv.telvy.core.designsystem.input.InputMode
import tv.telvy.core.designsystem.input.LocalInputMode
import tv.telvy.core.designsystem.theme.TelvyColors
import tv.telvy.core.designsystem.theme.TelvyMotion
import tv.telvy.core.designsystem.theme.TelvyStates
import tv.telvy.core.designsystem.theme.TelvyTheme
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * designsystem-v2 focus states v2 (§3.7): ring geometry, scale cap, animation and the component state matrix.
 * Rendered at density 1 (1dp = 1px) under the synthetic palette, whose roles are opaque and distinct, inside a
 * [Backdrop] frame that is [FRAME] (> FocusBleed) larger than the element on every side.
 */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion, plus helpers.
class FocusStatesV2Test {
    private val colors = syntheticTelvyColors()

    @Composable
    private fun Themed(
        mode: InputMode,
        motion: TelvyMotion = TelvyMotion(),
        content: @Composable () -> Unit,
    ) {
        CompositionLocalProvider(LocalDensity provides Density(1f)) {
            TelvyTheme(colors = colors, motion = motion) {
                CompositionLocalProvider(LocalInputMode provides mode, content = content)
            }
        }
    }

    @Composable
    private fun Framed(tag: String = FRAME_TAG, content: @Composable () -> Unit) {
        Box(Modifier.testTag(tag).background(Backdrop).padding(FRAME)) { content() }
    }

    @Composable
    private fun Plain(tag: String = TARGET, width: Dp = 40.dp, height: Dp = 40.dp, scale: Float? = 1f) {
        val highlight = if (scale == null) Modifier.focusHighlight() else Modifier.focusHighlight(focusedScale = scale)
        Box(Modifier.size(width, height).testTag(tag).then(highlight).focusable().background(Content))
    }

    private fun ComposeUiTest.capture(tag: String = FRAME_TAG): PixelMap =
        onNodeWithTag(tag).captureToImage().toPixelMap()

    private fun ComposeUiTest.focus(tag: String = TARGET) {
        onNodeWithTag(tag).requestFocus()
        onNodeWithTag(tag).assertIsFocused()
        waitForIdle()
    }

    /** Bounds of [tag] in px relative to the frame (density 1). */
    private fun ComposeUiTest.boundsInFrame(tag: String, frame: String = FRAME_TAG): IntBox {
        val f = onNodeWithTag(frame).getBoundsInRoot()
        val b = onNodeWithTag(tag).getBoundsInRoot()
        fun Dp.px() = value.roundToInt()
        return IntBox((b.left - f.left).px(), (b.top - f.top).px(), (b.right - f.left).px(), (b.bottom - f.top).px())
    }

    // --- AC-16: ring geometry ---

    /**
     * designsystem-v2 AC-16: with focusedScale = 1f a focused element in Remote mode has focusRingInner pixels 0–2dp
     * and focusRing pixels 2–5dp outside its bounds at the middle of each side; pixels inside are unchanged.
     */
    @Test
    fun ac16RingBandsOutsideBoundsInRemoteMode() = runComposeUiTest {
        setContent { Themed(InputMode.Remote) { Framed { Plain() } } }
        val before = capture()
        focus()
        val after = capture()
        val b = boundsInFrame(TARGET)
        val cx = (b.left + b.right) / 2
        val cy = (b.top + b.bottom) / 2
        val inner = colors.focusRingInner
        val ring = colors.focusRing
        // Inner band [0, 2) → offsets 0 and 1 outside; ring band [2, 5) → offsets 2, 3, 4.
        for (d in 0 until 2) {
            assertEquals(inner, after[cx, b.top - 1 - d], "top inner $d")
            assertEquals(inner, after[cx, b.bottom + d], "bottom inner $d")
            assertEquals(inner, after[b.left - 1 - d, cy], "left inner $d")
            assertEquals(inner, after[b.right + d, cy], "right inner $d")
        }
        for (d in 2 until 5) {
            assertEquals(ring, after[cx, b.top - 1 - d], "top ring $d")
            assertEquals(ring, after[cx, b.bottom + d], "bottom ring $d")
            assertEquals(ring, after[b.left - 1 - d, cy], "left ring $d")
            assertEquals(ring, after[b.right + d, cy], "right ring $d")
        }
        assertEquals(Backdrop, after[cx, b.top - 6], "nothing beyond the ring")
        for (y in b.top until b.bottom) {
            for (x in b.left until b.right) assertEquals(before[x, y], after[x, y], "inside ($x, $y)")
        }
    }

    /** designsystem-v2 AC-16 (extends designsystem AC-15): in Touch and Mouse modes focus changes no pixel. */
    @Test
    fun ac16NoRingInTouchAndMouseModes() {
        listOf(InputMode.Touch, InputMode.Mouse).forEach { mode ->
            runComposeUiTest {
                setContent { Themed(mode) { Framed { Plain(scale = null) } } }
                val before = capture()
                focus()
                assertTrue(before.same(capture()), "$mode: focus must not change the rendering")
            }
        }
    }

    // --- AC-17: ring on gold ---

    /**
     * designsystem-v2 AC-17: on a focused TelvyButton(Primary) the colours met walking inward from the backdrop at the
     * middle of every side are backdrop → focusRing → focusRingInner → primary: the ring never touches the gold fill.
     */
    @Test
    fun ac17InnerContourSeparatesRingFromGold() = runComposeUiTest {
        setContent {
            Themed(InputMode.Remote) {
                Framed { TelvyButton(onClick = {}, modifier = Modifier.testTag(TARGET)) { TelvyText("Play") } }
            }
        }
        focus()
        val map = capture()
        val b = boundsInFrame(TARGET)
        val cx = (b.left + b.right) / 2
        val cy = (b.top + b.bottom) / 2
        val known = listOf(Backdrop, colors.focusRing, colors.focusRingInner, colors.primary)
        val expected = known
        val scans = mapOf(
            "top" to (0..cy).map { cx to it },
            "bottom" to (map.height - 1 downTo cy).map { cx to it },
            "left" to (0..cx).map { it to cy },
            "right" to (map.width - 1 downTo cx).map { it to cy },
        )
        scans.forEach { (side, points) ->
            val sequence = map.knownSequence(points, known)
            assertEquals(expected, sequence.take(4), "$side: $sequence")
        }
    }

    // --- AC-18: scale and cap ---

    /** designsystem-v2 AC-18: a 100dp element with the default focusedScale draws its content scaled by 1.04. */
    @Test
    fun ac18DefaultScaleIs104() = runComposeUiTest {
        setContent { Themed(InputMode.Remote) { Framed { Plain(width = 100.dp, height = 100.dp, scale = null) } } }
        focus()
        val map = capture()
        val b = boundsInFrame(TARGET)
        val cy = (b.top + b.bottom) / 2
        val cx = (b.left + b.right) / 2
        assertEquals(104, (0 until map.width).count { map[it, cy] == Content }, "width scaled by 1.04")
        assertEquals(104, (0 until map.height).count { map[cx, it] == Content }, "height scaled by 1.04")
    }

    /**
     * designsystem-v2 AC-18: a 900dp × 64dp element draws its content at most FocusMaxScaleGrowth (7dp) beyond its
     * bounds per side, and no focused element — including one asking for focusedScale 1.5 — draws beyond FocusBleed.
     */
    @Test
    fun ac18ScaleIsCappedAndNothingDrawsBeyondFocusBleed() {
        val cases = listOf(Triple(900.dp, 64.dp, null), Triple(100.dp, 100.dp, 1.5f), Triple(40.dp, 40.dp, null))
        cases.forEach { (width, height, scale) ->
            runComposeUiTest {
                setContent {
                    Themed(InputMode.Remote) { Framed { Plain(width = width, height = height, scale = scale) } }
                }
                focus()
                val map = capture()
                val b = boundsInFrame(TARGET)
                val growth = FocusMaxScaleGrowth.value.roundToInt()
                val bleed = FocusBleed.value.roundToInt()
                for (y in 0 until map.height) {
                    for (x in 0 until map.width) {
                        val c = map[x, y]
                        val beyondGrowth = x < b.left - growth || x >= b.right + growth ||
                            y < b.top - growth || y >= b.bottom + growth
                        if (beyondGrowth) assertTrue(c != Content, "$width×$height: content at ($x, $y)")
                        val beyondBleed = x < b.left - bleed || x >= b.right + bleed ||
                            y < b.top - bleed || y >= b.bottom + bleed
                        if (beyondBleed) assertEquals(Backdrop, c, "$width×$height: drawn at ($x, $y)")
                    }
                }
                val cy = (b.top + b.bottom) / 2
                if (scale == null && width == 900.dp) {
                    // Capped at 1 + 14/900: exactly 7dp per side horizontally.
                    assertEquals(914, (0 until map.width).count { map[it, cy] == Content })
                }
            }
        }
    }

    // --- AC-19: animation ---

    @Composable
    private fun TwoTargets() {
        Row {
            Framed("frameA") { Plain("a", scale = null) }
            Framed("frameB") { Plain("b", scale = null) }
        }
    }

    /**
     * designsystem-v2 AC-19: with a manual clock the rendering at +50ms differs from the unfocused and the final
     * rendering and equals the final one from +fastMillis + one frame.
     */
    @Test
    fun ac19FocusAnimatesWithinFastMillis() = runComposeUiTest {
        val motion = TelvyMotion()
        mainClock.autoAdvance = false
        setContent { Themed(InputMode.Remote, motion) { TwoTargets() } }
        mainClock.advanceTimeByFrame()
        val unfocused = capture("frameA")
        onNodeWithTag("a").requestFocus()
        mainClock.advanceTimeBy(50)
        val mid = capture("frameA")
        mainClock.advanceTimeBy(motion.fastMillis + FRAME_MILLIS - 50)
        val atEnd = capture("frameA")
        mainClock.advanceTimeBy(500)
        val final = capture("frameA")
        assertFalse(mid.same(unfocused), "+50ms differs from unfocused")
        assertFalse(mid.same(final), "+50ms differs from final")
        assertTrue(atEnd.same(final), "final from +fastMillis + one frame")
    }

    /**
     * designsystem-v2 AC-19: A → B → A within 50ms is retargeted, not queued: after fastMillis (+ one frame) A shows
     * its final rendering and B its unfocused one.
     */
    @Test
    fun ac19FastFocusMovesRetarget() = runComposeUiTest {
        val motion = TelvyMotion()
        mainClock.autoAdvance = false
        setContent { Themed(InputMode.Remote, motion) { TwoTargets() } }
        mainClock.advanceTimeByFrame()
        val bUnfocused = capture("frameB")
        onNodeWithTag("a").requestFocus()
        mainClock.advanceTimeBy(500)
        val aFinal = capture("frameA")
        onNodeWithTag("b").requestFocus()
        mainClock.advanceTimeBy(FRAME_MILLIS * 2)
        onNodeWithTag("a").requestFocus()
        onNodeWithTag("a").assertIsFocused()
        mainClock.advanceTimeBy(motion.fastMillis + FRAME_MILLIS)
        assertTrue(capture("frameA").same(aFinal), "A at its final rendering")
        assertTrue(capture("frameB").same(bUnfocused), "B unfocused")
    }

    /** designsystem-v2 AC-19: with motion.reduced the final rendering appears on the first frame. */
    @Test
    fun ac19ReducedMotionSnaps() = runComposeUiTest {
        mainClock.autoAdvance = false
        setContent { Themed(InputMode.Remote, TelvyMotion(reduced = true)) { TwoTargets() } }
        mainClock.advanceTimeByFrame()
        onNodeWithTag("a").requestFocus()
        mainClock.advanceTimeByFrame()
        val first = capture("frameA")
        mainClock.advanceTimeBy(500)
        assertTrue(first.same(capture("frameA")), "final on the first frame")
    }

    /** designsystem-v2 AC-21: after a focus change with autoAdvance the UI becomes idle (no perpetual frames). */
    @Test
    fun ac21FocusChangeReachesIdle() = runComposeUiTest {
        setContent { Themed(InputMode.Remote) { TwoTargets() } }
        onNodeWithTag("a").requestFocus()
        waitForIdle()
        onNodeWithTag("b").requestFocus()
        waitForIdle()
        onNodeWithTag("b").assertIsFocused()
    }

    // --- AC-22 … AC-25: state matrix ---

    private enum class Kind { Primary, Secondary, Card, Chip }

    @Composable
    private fun Component(kind: Kind, onClick: () -> Unit = {}, selected: Boolean = false, enabled: Boolean = true) {
        val modifier = Modifier.testTag(TARGET)
        when (kind) {
            Kind.Primary -> TelvyButton(onClick, modifier, enabled) { TelvyText("Play") }
            Kind.Secondary -> TelvyButton(onClick, modifier, enabled, TelvyButtonStyle.Secondary) { TelvyText("More") }
            Kind.Card -> TelvyCard(onClick, modifier.size(80.dp, 48.dp)) { TelvyText("Card") }
            Kind.Chip -> TelvyChip("Chip", selected = selected, onClick = onClick, modifier = modifier)
        }
    }

    @OptIn(InternalComposeUiApi::class) // raw KeyEvent: the test input API refuses a repeated keyDown
    private fun ComposeUiTest.key(key: Key, type: KeyEventType) {
        onRoot().performKeyPress(KeyEvent(key, type))
        waitForIdle()
    }

    /** designsystem-v2 AC-22: per component, default / focused / pressed (Center held) differ pairwise (Remote). */
    @Test
    fun ac22DefaultFocusedPressedDiffer() {
        Kind.entries.forEach { kind ->
            runComposeUiTest {
                setContent { Themed(InputMode.Remote) { Framed { Component(kind) } } }
                val default = capture()
                focus()
                val focused = capture()
                key(Key.DirectionCenter, KeyEventType.KeyDown)
                val pressed = capture()
                key(Key.DirectionCenter, KeyEventType.KeyUp)
                assertDistinct(kind.name, "default" to default, "focused" to focused, "pressed" to pressed)
            }
        }
    }

    /**
     * designsystem-v2 AC-22: TelvyChip default / selected / focused / focused+selected differ pairwise; a selected
     * unfocused chip has no focusRing pixels and a focused unselected chip has no primary fill pixels.
     */
    @Test
    fun ac22ChipSelectionAndFocusAreDistinct() = runComposeUiTest {
        var selected by mutableStateOf(false)
        setContent { Themed(InputMode.Remote) { Framed { Component(Kind.Chip, selected = selected) } } }
        val default = capture()
        selected = true
        waitForIdle()
        val selectedOnly = capture()
        selected = false
        focus()
        val focusedOnly = capture()
        selected = true
        waitForIdle()
        val both = capture()
        assertDistinct(
            "chip",
            "default" to default,
            "selected" to selectedOnly,
            "focused" to focusedOnly,
            "focused+selected" to both,
        )
        assertFalse(selectedOnly.contains(colors.focusRing), "selection is never shown with the ring")
        assertFalse(focusedOnly.contains(colors.primary), "focus is never shown with the primary fill")
        assertTrue(both.contains(colors.focusRing) && both.contains(colors.primary), "focused+selected shows both")
    }

    /**
     * designsystem-v2 AC-23: DirectionCenter / Enter KeyDown on a focused TelvyButton draws the pressed overlay while
     * held; KeyUp clicks exactly once, also after repeated KeyDowns.
     */
    @Test
    fun ac23DpadPressDrawsOverlayAndClicksOnce() {
        listOf(Key.DirectionCenter, Key.Enter).forEach { pressKey ->
            runComposeUiTest {
                var clicks = 0
                setContent { Themed(InputMode.Remote) { Framed { Component(Kind.Primary, onClick = { clicks++ }) } } }
                focus()
                val focused = capture()
                key(pressKey, KeyEventType.KeyDown)
                assertFalse(capture().same(focused), "$pressKey held: pressed overlay")
                key(pressKey, KeyEventType.KeyDown)
                key(pressKey, KeyEventType.KeyDown)
                assertEquals(0, clicks, "$pressKey: no click while held")
                key(pressKey, KeyEventType.KeyUp)
                assertEquals(1, clicks, "$pressKey: exactly one click")
                assertTrue(capture().same(focused), "$pressKey released: overlay gone")
            }
        }
    }

    /**
     * designsystem-v2 AC-24: a mouse hover draws the hovered overlay on button, card and chip in Mouse mode; no ring
     * is drawn in Mouse mode even when the element is focused.
     */
    @Test
    fun ac24HoverOverlayAndNoRingInMouseMode() {
        Kind.entries.forEach { kind ->
            runComposeUiTest {
                setContent { Themed(InputMode.Mouse) { Framed { Component(kind) } } }
                val idle = capture()
                onNodeWithTag(TARGET).performMouseInput { moveTo(center) }
                waitForIdle()
                val hovered = capture()
                assertFalse(hovered.same(idle), "$kind: hovered overlay")
                focus()
                assertTrue(capture().same(hovered), "$kind: no ring in Mouse mode when focused")
                assertFalse(capture().contains(colors.focusRing), "$kind: no ring pixels")
            }
        }
    }

    /**
     * designsystem-v2 AC-25: a disabled TelvyButton is not focusable, is not clicked by Enter / Center / touch /
     * mouse, draws no hover or press overlay and renders at states.disabledAlpha.
     */
    @Test
    fun ac25DisabledButton() = runComposeUiTest {
        var clicks = 0
        setContent {
            Themed(InputMode.Mouse) { Framed { Component(Kind.Primary, onClick = { clicks++ }, enabled = false) } }
        }
        val idle = capture()
        onNodeWithTag(TARGET).assert(SemanticsMatcher.keyNotDefined(SemanticsActions.RequestFocus))
        key(Key.Enter, KeyEventType.KeyDown)
        key(Key.Enter, KeyEventType.KeyUp)
        key(Key.DirectionCenter, KeyEventType.KeyDown)
        key(Key.DirectionCenter, KeyEventType.KeyUp)
        onNodeWithTag(TARGET).performClick()
        onNodeWithTag(TARGET).performMouseInput {
            moveTo(center)
            press()
            release()
        }
        waitForIdle()
        assertEquals(0, clicks)
        onNodeWithTag(TARGET).performMouseInput { moveTo(center) }
        waitForIdle()
        assertTrue(capture().same(idle), "no hover overlay")
        onNodeWithTag(TARGET).performTouchInput { down(center) }
        waitForIdle()
        assertTrue(capture().same(idle), "no press overlay")
        onNodeWithTag(TARGET).performTouchInput { cancel() }

        val b = boundsInFrame(TARGET)
        val fill = idle[b.left + 6, (b.top + b.bottom) / 2]
        val expected = colors.primary.over(Backdrop, TelvyStates().disabledAlpha)
        assertTrue(fill.near(expected), "fill $fill ≈ primary at disabledAlpha $expected")
    }

    // --- AC-28: shapes ---

    /**
     * designsystem-v2 AC-28: TelvyButton and TelvyChip clip to the pill shape (corner pixel = backdrop) and the
     * bordered styles (Secondary button, unselected chip) draw the outline hairline along the edge; Primary and the
     * selected chip have no border.
     */
    @Test
    fun ac28PillShapesAndHairline() {
        data class Case(val kind: Kind, val selected: Boolean, val edge: (TelvyColors) -> Color)
        val cases = listOf(
            Case(Kind.Primary, false) { it.primary },
            Case(Kind.Secondary, false) { it.outline },
            Case(Kind.Chip, false) { it.outline },
            Case(Kind.Chip, true) { it.primary },
        )
        cases.forEach { case ->
            runComposeUiTest {
                setContent { Themed(InputMode.Touch) { Framed { Component(case.kind, selected = case.selected) } } }
                val map = capture()
                val b = boundsInFrame(TARGET)
                val cx = (b.left + b.right) / 2
                val name = "${case.kind} selected=${case.selected}"
                assertEquals(Backdrop, map[b.left, b.top], "$name: top-left corner clipped by the pill")
                assertEquals(Backdrop, map[b.right - 1, b.bottom - 1], "$name: bottom-right corner clipped by the pill")
                assertEquals(case.edge(colors), map[cx, b.top], "$name: top edge")
                assertEquals(case.edge(colors), map[cx, b.bottom - 1], "$name: bottom edge")
            }
        }
    }

    private class IntBox(val left: Int, val top: Int, val right: Int, val bottom: Int)

    private companion object {
        const val FRAME_TAG = "frame"
        const val TARGET = "target"
        const val FRAME_MILLIS = 16L
        val FRAME = 20.dp
        val Backdrop = Color.Black
        val Content = Color(0xFF3060C0)
    }
}

private fun assertDistinct(name: String, vararg renderings: Pair<String, PixelMap>) {
    for (i in renderings.indices) {
        for (j in i + 1 until renderings.size) {
            val (a, ma) = renderings[i]
            val (b, mb) = renderings[j]
            assertFalse(ma.same(mb), "$name: $a equals $b")
        }
    }
}

/** Colours of [known] met along [points], with unknown (anti-aliased) pixels dropped and repeats collapsed. */
private fun PixelMap.knownSequence(points: List<Pair<Int, Int>>, known: List<Color>): List<Color> {
    val result = mutableListOf<Color>()
    points.forEach { (x, y) ->
        val c = this[x, y]
        if (c in known && result.lastOrNull() != c) result += c
    }
    return result
}

private fun PixelMap.same(other: PixelMap): Boolean = width == other.width && height == other.height &&
    (0 until height).all { y -> (0 until width).all { x -> this[x, y] == other[x, y] } }

private fun PixelMap.contains(color: Color): Boolean {
    for (y in 0 until height) for (x in 0 until width) if (this[x, y] == color) return true
    return false
}

private fun Color.over(backdrop: Color, alpha: Float): Color = Color(
    red = backdrop.red + (red - backdrop.red) * alpha,
    green = backdrop.green + (green - backdrop.green) * alpha,
    blue = backdrop.blue + (blue - backdrop.blue) * alpha,
)

private fun Color.near(other: Color): Boolean =
    abs(red - other.red) <= TOLERANCE && abs(green - other.green) <= TOLERANCE && abs(blue - other.blue) <= TOLERANCE

private const val TOLERANCE = 3f / 255f
