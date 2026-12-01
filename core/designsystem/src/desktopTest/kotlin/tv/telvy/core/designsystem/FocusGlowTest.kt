package tv.telvy.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.AdaptiveInfo
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyCard
import tv.telvy.core.designsystem.component.TelvyChip
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.FocusGlowBleed
import tv.telvy.core.designsystem.focus.focusGlowBrushCount
import tv.telvy.core.designsystem.focus.focusHighlight
import tv.telvy.core.designsystem.input.InputMode
import tv.telvy.core.designsystem.input.LocalInputMode
import tv.telvy.core.designsystem.theme.TelvyColors
import tv.telvy.core.designsystem.theme.TelvyMotion
import tv.telvy.core.designsystem.theme.TelvyStrokes
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.darkTelvyColors
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * designsystem-v2 §3.7.1 focus glow (AC-31…AC-36, AC-38, AC-39). Rendered at density 1 (1dp = 1px) on the dark
 * palette's `background`, inside a frame [FRAME] (> FocusGlowBleed) larger than the element on every side.
 */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion, plus helpers.
class FocusGlowTest {
    private val dark = darkTelvyColors()
    private val glowExtent = TelvyStrokes().focusGlow.value.roundToInt()

    @Composable
    private fun Themed(
        mode: InputMode = InputMode.Remote,
        device: DeviceType = DeviceType.Tv,
        colors: TelvyColors = dark,
        motion: TelvyMotion = TelvyMotion(),
        content: @Composable () -> Unit,
    ) {
        CompositionLocalProvider(LocalDensity provides Density(1f)) {
            TelvyTheme(colors = colors, motion = motion) {
                CompositionLocalProvider(
                    LocalInputMode provides mode,
                    LocalAdaptiveInfo provides AdaptiveInfo.of(device, 1000.dp, 600.dp),
                    content = content,
                )
            }
        }
    }

    @Composable
    private fun Framed(tag: String = FRAME_TAG, backdrop: Color = dark.background, content: @Composable () -> Unit) {
        Box(Modifier.testTag(tag).background(backdrop).padding(FRAME)) { content() }
    }

    /** The glow node as TelvyCard uses it, with an exact [scale] for geometry checks; opaque fill like a card. */
    @Composable
    private fun Glowing(tag: String = TARGET, glow: Boolean = true, scale: Float = 1f, fill: Color = dark.surface) {
        Box(
            Modifier.size(WIDTH, HEIGHT).testTag(tag)
                .focusHighlight(RoundedCornerShape(CORNER), focusedScale = scale, glow = glow)
                .focusable()
                .background(fill),
        )
    }

    @Composable
    private fun Card(tag: String = TARGET) {
        TelvyCard(onClick = {}, modifier = Modifier.size(WIDTH, HEIGHT).testTag(tag)) {}
    }

    private fun ComposeUiTest.capture(tag: String = FRAME_TAG): PixelMap =
        onNodeWithTag(tag).captureToImage().toPixelMap()

    private fun ComposeUiTest.focus(tag: String = TARGET) {
        onNodeWithTag(tag).requestFocus()
        onNodeWithTag(tag).assertIsFocused()
        waitForIdle()
    }

    private fun ComposeUiTest.boundsInFrame(tag: String = TARGET, frame: String = FRAME_TAG): IntRect {
        val f = onNodeWithTag(frame).getBoundsInRoot()
        val b = onNodeWithTag(tag).getBoundsInRoot()
        fun Dp.px() = value.roundToInt()
        return IntRect((b.left - f.left).px(), (b.top - f.top).px(), (b.right - f.left).px(), (b.bottom - f.top).px())
    }

    /** Pixels of [a] and [b] at distance > [band] from [bounds] (the ring band and scale growth are excluded). */
    private fun outsideEqual(a: PixelMap, b: PixelMap, bounds: IntRect, band: Int): Boolean {
        for (y in 0 until a.height) {
            for (x in 0 until a.width) {
                val inside = x >= bounds.left - band && x < bounds.right + band &&
                    y >= bounds.top - band && y < bounds.bottom + band
                if (!inside && a[x, y] != b[x, y]) return false
            }
        }
        return true
    }

    // --- AC-31: token in use ---

    /** designsystem-v2 AC-31 (AC-4 extension): a synthetic `focusGlow` is what a focused card's glow pixels show. */
    @Test
    fun ac31SyntheticFocusGlowIsUsed() {
        val glows = listOf(Color(0xFF0000FF), Color(0xFF00FF00)).map { glow ->
            val colors = dark.copy(focusGlow = glow.copy(alpha = 0.35f))
            var pixel = Color.Unspecified
            runComposeUiTest {
                setContent { Themed(colors = colors) { Framed { Card() } } }
                focus()
                val b = boundsInFrame()
                pixel = capture()[(b.left + b.right) / 2, b.top - 8]
            }
            glow to pixel
        }
        val (blue, onBlue) = glows[0]
        val (green, onGreen) = glows[1]
        assertTrue(onBlue.blue > dark.background.blue + 0.05f && onBlue.green < 0.1f, "blue glow: $onBlue ($blue)")
        assertTrue(
            onGreen.green > dark.background.green + 0.05f && onGreen.blue < 0.1f,
            "green glow: $onGreen ($green)",
        )
    }

    // --- AC-32: geometry ---

    /**
     * designsystem-v2 AC-32: with focusedScale = 1f, at the middle of every side the glow tints the pixel 6dp
     * outside, decreases monotonically outward and is gone from strokes.focusGlow + 1dp; it is at its peak right
     * outside the ring and follows the rounded-rect outline (same tint at the same distance on every side and
     * around the corner rounding).
     */
    @Test
    fun ac32GlowGeometry() = runComposeUiTest {
        setContent { Themed { Framed { Glowing() } } }
        focus()
        val map = capture()
        val b = boundsInFrame()
        val cx = (b.left + b.right) / 2
        val cy = (b.top + b.bottom) / 2
        val bg = dark.background
        val sides = mapOf<String, (Int) -> Color>(
            "top" to { d -> map[cx, b.top - 1 - d] },
            "bottom" to { d -> map[cx, b.bottom + d] },
            "left" to { d -> map[b.left - 1 - d, cy] },
            "right" to { d -> map[b.right + d, cy] },
        )
        sides.forEach { (side, at) ->
            assertTrue(at(6).tint(bg) > 0f, "$side: tinted at 6dp (${at(6)})")
            assertEquals(bg, at(glowExtent + 1), "$side: nothing at focusGlow + 1dp")
            assertTrue(at(6).red > bg.red, "$side: tinted towards focusRing")
        }
        sides.forEach { (side, at) ->
            val tints = (6..glowExtent + 1).map { at(it).tint(bg) }
            tints.zipWithNext().forEachIndexed { i, (near, far) ->
                assertTrue(far <= near + TOLERANCE, "$side: tint rises at ${6 + i + 1}dp: $tints")
            }
            assertTrue(tints.first() > tints[tints.size / 2], "$side: tint falls off: $tints")
        }
        // Peak right outside the ring (5dp), then linear: the pixel centred at 5.5dp is peak × (1 − 0.5 / (G − 5)).
        val ringEdge = RING_EDGE
        val expected = dark.focusGlow.copy(alpha = dark.focusGlow.alpha * (1f - 0.5f / (glowExtent - ringEdge)))
            .compositeOver(bg)
        sides.forEach { (side, at) ->
            assertTrue(at(ringEdge).near(expected), "$side: peak outside the ring ${at(ringEdge)}")
        }
        // Rounded-rect shape: equal tint at equal distance on every side, and around the corner rounding.
        for (d in 6..glowExtent) {
            val top = sides.getValue("top")(d)
            sides.forEach { (side, at) -> assertTrue(at(d).near(top), "$side vs top at ${d}dp: ${at(d)} vs $top") }
        }
        val radius = CORNER.value
        val diagonal = (radius + CORNER_PROBE + 0.5f) / kotlin.math.sqrt(2f)
        val corner = map[(b.left + radius - diagonal).toInt(), (b.top + radius - diagonal).toInt()]
        val side = sides.getValue("top")(CORNER_PROBE)
        assertTrue(corner.near(side, CORNER_TOLERANCE), "corner follows the rounding: $corner vs $side")
    }

    /**
     * designsystem-v2 AC-32: pixels inside the bounds and the ring/inner-contour bands equal the focused rendering
     * without glow (content not tinted).
     */
    @Test
    fun ac32ContentAndRingUnchanged() {
        val renderings = listOf(true, false).map { glow ->
            var map: PixelMap? = null
            var bounds: IntRect? = null
            runComposeUiTest {
                setContent { Themed { Framed { Glowing(glow = glow) } } }
                focus()
                map = capture()
                bounds = boundsInFrame()
            }
            map!! to bounds!!
        }
        val (withGlow, b) = renderings[0]
        val without = renderings[1].first
        val ring = (TelvyStrokes().focusGap + TelvyStrokes().focusRing).value.roundToInt()
        for (y in b.top until b.bottom) {
            for (x in b.left until b.right) assertEquals(without[x, y], withGlow[x, y], "inside ($x, $y)")
        }
        // The ring/inner-contour bands of AC-16, at the middle of each side.
        val cx = (b.left + b.right) / 2
        val cy = (b.top + b.bottom) / 2
        for (d in 0 until ring) {
            assertEquals(without[cx, b.top - 1 - d], withGlow[cx, b.top - 1 - d], "top band $d")
            assertEquals(without[cx, b.bottom + d], withGlow[cx, b.bottom + d], "bottom band $d")
            assertEquals(without[b.left - 1 - d, cy], withGlow[b.left - 1 - d, cy], "left band $d")
            assertEquals(without[b.right + d, cy], withGlow[b.right + d, cy], "right band $d")
        }
    }

    /** designsystem-v2 AC-32: with the default scale no pixel beyond FocusGlowBleed of the unscaled bounds changes. */
    @Test
    fun ac32NothingBeyondFocusGlowBleed() = runComposeUiTest {
        setContent { Themed { Framed { Card() } } }
        val before = capture()
        focus()
        val after = capture()
        val b = boundsInFrame()
        assertFalse(outsideEqual(before, after, b, FocusBleed.value.roundToInt()), "the card glows beyond the ring")
        assertTrue(outsideEqual(before, after, b, FocusGlowBleed.value.roundToInt()), "beyond FocusGlowBleed")
    }

    // --- AC-33: peak bound ---

    /** designsystem-v2 AC-33: no glow pixel outside the ring is more tinted than background ⊕ focusGlow (full). */
    @Test
    fun ac33PeakBound() = runComposeUiTest {
        setContent { Themed { Framed { Card() } } }
        focus()
        val map = capture()
        val b = boundsInFrame()
        val bg = dark.background
        val peak = dark.focusGlow.compositeOver(bg)
        val band = FocusBleed.value.roundToInt()
        var tinted = 0
        for (y in 0 until map.height) {
            for (x in 0 until map.width) {
                val inside = x >= b.left - band && x < b.right + band && y >= b.top - band && y < b.bottom + band
                if (inside) continue
                val p = map[x, y]
                if (p != bg) tinted++
                assertTrue(abs(p.red - bg.red) <= abs(peak.red - bg.red) + TOLERANCE, "red ($x, $y): $p")
                assertTrue(abs(p.green - bg.green) <= abs(peak.green - bg.green) + TOLERANCE, "green ($x, $y): $p")
                assertTrue(abs(p.blue - bg.blue) <= abs(peak.blue - bg.blue) + TOLERANCE, "blue ($x, $y): $p")
            }
        }
        assertTrue(tinted > 0, "the glow is drawn outside the ring")
    }

    // --- AC-34: who glows ---

    /**
     * designsystem-v2 AC-34: a focused TelvyCard glows; focused TelvyButton (both styles) and TelvyChip do not
     * (outside the ring band their rendering equals the unfocused one).
     */
    @Test
    fun ac34OnlyCardsGlow() {
        val components: Map<String, @Composable () -> Unit> = mapOf(
            "card" to { Card() },
            "primary" to { TelvyButton(onClick = {}, modifier = Modifier.testTag(TARGET)) { TelvyText("Play") } },
            "secondary" to {
                TelvyButton(onClick = {}, style = TelvyButtonStyle.Secondary, modifier = Modifier.testTag(TARGET)) {
                    TelvyText("Later")
                }
            },
            "chip" to { TelvyChip("Music", selected = false, onClick = {}, modifier = Modifier.testTag(TARGET)) },
        )
        components.forEach { (name, component) ->
            runComposeUiTest {
                setContent { Themed { Framed { component() } } }
                val before = capture()
                focus()
                val glows = !outsideEqual(before, capture(), boundsInFrame(), FocusBleed.value.roundToInt())
                assertEquals(name == "card", glows, "$name glows")
            }
        }
    }

    /**
     * designsystem-v2 AC-34: TelvyCard is the only caller passing `glow = true`, so navigation items, settings rows,
     * tabs, header actions, player controls and every other direct `focusHighlight` user keep ring + scale only.
     */
    @Test
    fun ac34OnlyTelvyCardPassesGlow() {
        val root = File("../..")
        val callers = listOf("app", "core", "feature").flatMap { dir ->
            File(root, dir).walkTopDown()
                .filter { it.isFile && it.extension == "kt" && "/src/" in it.path && "Test/" !in it.path }
                .filter { "/build/" !in it.path && "glow = true" in it.readText() }
                .map { it.name }
                .toList()
        }
        assertEquals(listOf("TelvyComponents.kt"), callers)
        val components = File("src/commonMain/kotlin/tv/telvy/core/designsystem/component/TelvyComponents.kt")
        assertEquals(1, Regex("glow = true").findAll(components.readText()).count(), "TelvyCard only")
    }

    // --- AC-35: mode gating ---

    /**
     * designsystem-v2 AC-35: on TV a focused card draws nothing in Touch and Mouse modes; on Phone and Desktop it
     * draws no glow in any mode (outside the ring band the rendering equals the unfocused one).
     */
    @Test
    fun ac35GlowOnlyInRemoteModeOnTv() {
        runComposeUiTest {
            setContent { Themed { Framed { Card() } } }
            val before = capture()
            focus()
            assertFalse(outsideEqual(before, capture(), boundsInFrame(), FocusBleed.value.roundToInt()), "TV Remote")
        }
        val cases = listOf(InputMode.Touch, InputMode.Mouse).map { DeviceType.Tv to it } +
            listOf(DeviceType.Phone, DeviceType.Desktop).flatMap { d -> InputMode.entries.map { d to it } }
        cases.forEach { (device, mode) ->
            runComposeUiTest {
                setContent { Themed(mode = mode, device = device) { Framed { Card() } } }
                val before = capture()
                focus()
                val after = capture()
                if (mode == InputMode.Remote) {
                    assertTrue(outsideEqual(before, after, boundsInFrame(), FocusBleed.value.roundToInt()), "$device")
                } else {
                    assertTrue(after.same(before), "$device $mode: nothing changes")
                }
            }
        }
    }

    // --- AC-36: animation ---

    @Composable
    private fun TwoCards() {
        Row {
            Framed("frameA") { Card("a") }
            Framed("frameB") { Card("b") }
        }
    }

    /**
     * The glow pixel above the top middle of a card. The spec's 6dp assumes focusedScale = 1f; TelvyCard scales by
     * 1.04, which moves its ring over that pixel, so the sample is taken just beyond FocusBleed instead.
     */
    private fun ComposeUiTest.glowPixel(frame: String, tag: String): Color {
        val b = boundsInFrame(tag, frame)
        return capture(frame)[(b.left + b.right) / 2, b.top - 1 - GLOW_SAMPLE]
    }

    /**
     * designsystem-v2 AC-36: at +50ms the glow pixel above the top middle is between its unfocused and final
     * values and reaches the final value with the ring (+fastMillis + one frame).
     */
    @Test
    fun ac36GlowAnimatesWithTheRing() = runComposeUiTest {
        val motion = TelvyMotion()
        mainClock.autoAdvance = false
        setContent { Themed(motion = motion) { TwoCards() } }
        mainClock.advanceTimeByFrame()
        val unfocused = glowPixel("frameA", "a").tint(dark.background)
        onNodeWithTag("a").requestFocus()
        mainClock.advanceTimeBy(50)
        val mid = glowPixel("frameA", "a").tint(dark.background)
        mainClock.advanceTimeBy(motion.fastMillis + FRAME_MILLIS - 50)
        val atEnd = capture("frameA")
        mainClock.advanceTimeBy(500)
        val final = capture("frameA")
        val finalTint = glowPixel("frameA", "a").tint(dark.background)
        assertTrue(mid > unfocused && mid < finalTint, "+50ms: $unfocused < $mid < $finalTint")
        assertTrue(atEnd.same(final), "final glow with the ring at +fastMillis + one frame")
    }

    /** designsystem-v2 AC-36: A → B → A within 50ms leaves A fully glowing and B without glow after fastMillis. */
    @Test
    fun ac36FastFocusMovesRetarget() = runComposeUiTest {
        val motion = TelvyMotion()
        mainClock.autoAdvance = false
        setContent { Themed(motion = motion) { TwoCards() } }
        mainClock.advanceTimeByFrame()
        val bUnfocused = capture("frameB")
        onNodeWithTag("a").requestFocus()
        mainClock.advanceTimeBy(500)
        val aFinal = capture("frameA")
        assertTrue(glowPixel("frameA", "a").tint(dark.background) > 0f, "A glows")
        onNodeWithTag("b").requestFocus()
        mainClock.advanceTimeBy(FRAME_MILLIS * 2)
        onNodeWithTag("a").requestFocus()
        onNodeWithTag("a").assertIsFocused()
        mainClock.advanceTimeBy(motion.fastMillis + FRAME_MILLIS)
        assertTrue(capture("frameA").same(aFinal), "A glows fully")
        assertTrue(capture("frameB").same(bUnfocused), "B without glow")
    }

    /** designsystem-v2 AC-36: with motion.reduced the full glow appears on the first frame. */
    @Test
    fun ac36ReducedMotionSnaps() = runComposeUiTest {
        mainClock.autoAdvance = false
        setContent { Themed(motion = TelvyMotion(reduced = true)) { TwoCards() } }
        mainClock.advanceTimeByFrame()
        onNodeWithTag("a").requestFocus()
        mainClock.advanceTimeByFrame()
        val first = glowPixel("frameA", "a")
        mainClock.advanceTimeBy(500)
        assertTrue(first.tint(dark.background) > 0f, "glowing on the first frame")
        assertEquals(glowPixel("frameA", "a"), first, "full glow on the first frame")
    }

    // --- AC-38: brush cache ---

    /**
     * designsystem-v2 AC-38: the glow brush is built on the first glow draw only; a focus animation of ≥ 10 frames
     * (and the way back) builds none.
     */
    @Test
    fun ac38BrushBuiltOnceAcrossTheAnimation() = runComposeUiTest {
        mainClock.autoAdvance = false
        setContent { Themed(motion = TelvyMotion(fastMillis = 400)) { TwoCards() } }
        mainClock.advanceTimeByFrame()
        onNodeWithTag("a").requestFocus()
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()
        val afterFirstDraw = focusGlowBrushCount
        repeat(FRAMES) { mainClock.advanceTimeByFrame() }
        onNodeWithTag("b").requestFocus()
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()
        val afterB = focusGlowBrushCount
        repeat(FRAMES) { mainClock.advanceTimeByFrame() }
        assertEquals(afterB, focusGlowBrushCount, "no brush per animation frame (B)")
        assertEquals(afterFirstDraw + 1, afterB, "B builds its own brush once; A built none while animating")
    }

    // --- AC-39: no offscreen work ---

    /** designsystem-v2 AC-39: FocusHighlight.kt uses no offscreen pass, layer, shadow or blur. */
    @Test
    fun ac39NoOffscreenWorkInFocusHighlight() {
        val source = File("src/commonMain/kotlin/tv/telvy/core/designsystem/focus/FocusHighlight.kt").readText()
        listOf("graphicsLayer", "shadow(", "blur", "RenderEffect", "saveLayer", "CompositingStrategy.Offscreen")
            .forEach { assertFalse(it in source, "FocusHighlight.kt uses $it") }
        assertTrue("radialGradient" in source, "the glow is a plain gradient fill")
    }

    private data class IntRect(val left: Int, val top: Int, val right: Int, val bottom: Int)

    private companion object {
        const val FRAME_TAG = "frame"
        const val TARGET = "target"
        const val FRAME_MILLIS = 16L
        const val FRAMES = 12
        const val GLOW_SAMPLE = 14
        const val RING_EDGE = 5
        const val CORNER_PROBE = 10
        const val CORNER_TOLERANCE = 6f / 255f
        val CORNER = 8.dp
        const val TOLERANCE = 2f / 255f
        val FRAME = 40.dp
        val WIDTH = 160.dp
        val HEIGHT = 100.dp
    }
}

private fun Color.near(other: Color, tolerance: Float = 3f / 255f): Boolean =
    abs(red - other.red) <= tolerance && abs(green - other.green) <= tolerance && abs(blue - other.blue) <= tolerance

/** Largest per-channel distance from [backdrop]. */
private fun Color.tint(backdrop: Color): Float =
    maxOf(abs(red - backdrop.red), abs(green - backdrop.green), abs(blue - backdrop.blue))

private fun PixelMap.same(other: PixelMap): Boolean = width == other.width && height == other.height &&
    (0 until height).all { y -> (0 until width).all { x -> this[x, y] == other[x, y] } }
