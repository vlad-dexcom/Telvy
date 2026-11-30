package tv.telvy.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.AdaptiveInfo
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyCard
import tv.telvy.core.designsystem.component.TelvyChip
import tv.telvy.core.designsystem.component.TelvyLoading
import tv.telvy.core.designsystem.component.TelvySurface
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.ElevationLevel
import tv.telvy.core.designsystem.theme.TelvyColors
import tv.telvy.core.designsystem.theme.TelvyFontFamilies
import tv.telvy.core.designsystem.theme.TelvyMotion
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.designsystem.theme.TelvyStates
import tv.telvy.core.designsystem.theme.TelvyStrokes
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.TelvyTypography
import tv.telvy.core.designsystem.theme.darkTelvyColors
import tv.telvy.core.designsystem.theme.rememberTelvyFontFamilies
import tv.telvy.core.designsystem.theme.tabularNumbers
import tv.telvy.core.designsystem.theme.telvyElevation
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ThemeV2UiTest {
    private val synthetic = syntheticTelvyColors()
    private val dark = darkTelvyColors()

    /** designsystem-v2 AC-1: TelvyRoot without arguments provides darkTelvyColors(). */
    @Test
    fun ac1RootProvidesDarkColors() = runComposeUiTest {
        var seen: TelvyColors? = null
        setContent { TelvyRoot { seen = TelvyTheme.colors } }
        assertEquals(dark, seen)
    }

    /** designsystem-v2 AC-15: TelvyRoot provides motion.reduced = rememberReducedMotion(), false on Desktop. */
    @Test
    fun ac15RootProvidesReducedMotionFalseOnDesktop() = runComposeUiTest {
        var motion: TelvyMotion? = null
        setContent { TelvyRoot { motion = TelvyTheme.motion } }
        assertEquals(TelvyMotion(reduced = false), motion)
    }

    /** designsystem-v2 AC-12: TelvyTheme.strokes, .motion and .states expose the provided values. */
    @Test
    fun ac12ThemeExposesStrokesMotionStates() = runComposeUiTest {
        val strokes = TelvyStrokes(hairline = 2.dp)
        val motion = TelvyMotion(fastMillis = 1, reduced = true)
        val states = TelvyStates(hoveredAlpha = 0.5f)
        var seen: Triple<TelvyStrokes, TelvyMotion, TelvyStates>? = null
        setContent {
            TelvyTheme(strokes = strokes, motion = motion, states = states) {
                seen = Triple(TelvyTheme.strokes, TelvyTheme.motion, TelvyTheme.states)
            }
        }
        assertSame(strokes, seen?.first)
        assertSame(motion, seen?.second)
        assertSame(states, seen?.third)
    }

    // --- AC-4: token-only components ---

    private class Expectation(val tag: String, val fill: (TelvyColors) -> Color, val text: (TelvyColors) -> Color)

    @Composable
    private fun Components() {
        TelvyButton(onClick = {}, modifier = Modifier.testTag("primary")) { TelvyText(GLYPHS) }
        TelvyButton(onClick = {}, style = TelvyButtonStyle.Secondary, modifier = Modifier.testTag("secondary")) {
            TelvyText(GLYPHS)
        }
        TelvyChip(GLYPHS, selected = false, onClick = {}, modifier = Modifier.testTag("chip"))
        TelvyChip(GLYPHS, selected = true, onClick = {}, modifier = Modifier.testTag("chipSelected"))
        TelvyCard(onClick = {}, modifier = Modifier.testTag("card")) { TelvyText(GLYPHS) }
        TelvySurface(modifier = Modifier.testTag("surface")) { TelvyText(GLYPHS) }
        Box(Modifier.testTag("text").background(TelvyTheme.colors.background)) { TelvyText(GLYPHS) }
        Box(Modifier.size(400.dp, 80.dp).testTag("loading").background(TelvyTheme.colors.background)) {
            TelvyLoading()
        }
    }

    private val expectations = listOf(
        Expectation("primary", { it.primary }, { it.onPrimary }),
        Expectation("secondary", { it.surfaceVariant }, { it.onSurface }),
        Expectation("chip", { it.surface }, { it.onSurfaceVariant }),
        Expectation("chipSelected", { it.primary }, { it.onPrimary }),
        Expectation("card", { it.surface }, { it.onSurface }),
        Expectation("surface", { it.surface }, { it.onSurface }),
        Expectation("text", { it.background }, { it.onBackground }),
        Expectation("loading", { it.background }, { it.onBackground }),
    )

    private fun ComposeUiTest.renderAll(colors: TelvyColors): Map<String, PixelMap> {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(3f)) {
                TelvyTheme(colors = colors) {
                    Column { Components() }
                }
            }
        }
        waitForIdle()
        return expectations.associate { it.tag to onNodeWithTag(it.tag).captureToImage().toPixelMap() }
    }

    /**
     * designsystem-v2 AC-4: TelvyButton (both styles), TelvyChip (selected and not), TelvyCard, TelvySurface,
     * TelvyText and TelvyLoading under a synthetic palette render differently from dark, and their fill and text
     * pixels equal the synthetic roles — a new ThemeVariant needs no component change. Fill/text roles follow the
     * PR-D2 component styles of §3.7 (secondary text `onSurface`, chip and card fill `surface`).
     */
    @Test
    fun ac4ComponentsUseTokensOnly() {
        val darkPixels = mutableMapOf<String, PixelMap>()
        runComposeUiTest { darkPixels += renderAll(dark) }
        runComposeUiTest {
            val synthPixels = renderAll(synthetic)
            expectations.forEach { e ->
                val s = synthPixels.getValue(e.tag)
                val d = darkPixels.getValue(e.tag)
                assertFalse(s.same(d), "${e.tag}: synthetic rendering equals dark")
                assertEquals(e.fill(synthetic), s[FILL_SAMPLE_X, s.height / 2], "${e.tag}: fill")
                assertTrue(s.contains(e.text(synthetic)), "${e.tag}: text in ${e.text(synthetic)}")
                assertFalse(s.contains(e.fill(dark)) && e.fill(dark) != e.fill(synthetic), "${e.tag}: dark fill leaked")
            }
        }
    }

    // --- AC-7 / AC-8: fonts ---

    /**
     * designsystem-v2 AC-7: under TelvyTheme, titleLarge / bodyMedium use the Manrope / Inter families of
     * rememberTelvyFontFamilies(), and Latin and Cyrillic text renders at widths different from FontFamily.Default.
     */
    @Test
    fun ac7BundledFontsAreLoadedAndUsed() = runComposeUiTest {
        var typography: TelvyTypography? = null
        var fonts: TelvyFontFamilies? = null
        val widths = mutableMapOf<String, Pair<Int, Int>>()
        setContent {
            TelvyTheme {
                typography = TelvyTheme.typography
                fonts = rememberTelvyFontFamilies()
                val measurer = rememberTextMeasurer()
                fun width(text: String, style: TextStyle) = measurer.measure(text, style).size.width
                listOf(CYRILLIC, LATIN).forEach { text ->
                    val styles = listOf(
                        "titleLarge" to TelvyTheme.typography.titleLarge,
                        "bodyMedium" to TelvyTheme.typography.bodyMedium,
                    )
                    styles.forEach { (name, style) ->
                        widths["$name $text"] =
                            width(text, style) to width(text, style.copy(fontFamily = FontFamily.Default))
                    }
                }
            }
        }
        waitForIdle()
        val f = assertNotNull(fonts)
        val t = assertNotNull(typography)
        assertEquals(f.heading, t.titleLarge.fontFamily)
        assertEquals(f.body, t.bodyMedium.fontFamily)
        assertNotEquals(f.heading, f.body)
        assertEquals(4, widths.size)
        widths.forEach { (key, pair) -> assertNotEquals(pair.first, pair.second, "$key: bundled vs default width") }
    }

    /** designsystem-v2 AC-8: with tabularNumbers() "00:00" and "11:11" have equal widths in Inter and Manrope. */
    @Test
    fun ac8TabularDigitsHaveEqualWidths() = runComposeUiTest {
        val widths = mutableMapOf<String, Pair<Float, Float>>()
        setContent {
            TelvyTheme {
                val measurer = rememberTextMeasurer()
                val fonts = rememberTelvyFontFamilies()
                val label = TelvyTheme.typography.labelMedium.tabularNumbers()
                mapOf("Inter" to label, "Manrope" to label.copy(fontFamily = fonts.heading)).forEach { (name, style) ->
                    widths[name] = measurer.measure("00:00", style).multiParagraph.width to
                        measurer.measure("11:11", style).multiParagraph.width
                }
            }
        }
        waitForIdle()
        assertEquals(setOf("Inter", "Manrope"), widths.keys)
        widths.forEach { (name, pair) ->
            val (zeros, ones) = pair
            assertTrue(abs(zeros - ones) <= 0.5f, "$name: 00:00=$zeros 11:11=$ones")
        }
    }

    // --- AC-13: elevation ---

    private fun ComposeUiTest.elevated(level: ElevationLevel, device: DeviceType): PixelMap {
        setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f),
                LocalAdaptiveInfo provides AdaptiveInfo.of(device, 960.dp, 540.dp),
            ) {
                TelvyTheme(colors = synthetic) {
                    Box(Modifier.testTag("frame").background(Color.White).padding(40.dp)) {
                        Box(Modifier.size(60.dp).telvyElevation(level, RectangleShape))
                    }
                }
            }
        }
        waitForIdle()
        return onNodeWithTag("frame").captureToImage().toPixelMap()
    }

    /**
     * designsystem-v2 AC-13: telvyElevation fills with the role of §3.5; at Level2/Level3 pixels outside the shape
     * differ from the backdrop on Desktop and Phone (shadow) and equal it on TV.
     */
    @Test
    fun ac13ElevationFillsAndShadows() {
        val fills = mapOf(
            ElevationLevel.Level0 to synthetic.background,
            ElevationLevel.Level1 to synthetic.surface,
            ElevationLevel.Level2 to synthetic.surfaceVariant,
            ElevationLevel.Level3 to synthetic.surfaceActive,
        )
        DeviceType.entries.forEach { device ->
            ElevationLevel.entries.forEach { level ->
                runComposeUiTest {
                    val map = elevated(level, device)
                    assertEquals(fills.getValue(level), map[70, 70], "$device $level fill")
                    // Just below the shape: shadow region.
                    val below = (0 until 4).map { dy -> map[70, 100 + 2 + dy] }
                    val hasShadow = below.any { it != Color.White }
                    val expectShadow = device != DeviceType.Tv &&
                        (level == ElevationLevel.Level2 || level == ElevationLevel.Level3)
                    assertEquals(expectShadow, hasShadow, "$device $level shadow: $below")
                }
            }
        }
    }

    private companion object {
        const val GLYPHS = "ЖЖЖ"

        /** 2dp at density 3: inside the fill, past the 1dp `outline` hairline of PR-D2's bordered styles. */
        const val FILL_SAMPLE_X = 6
        const val CYRILLIC = "Съешь ещё этих мягких булок"
        const val LATIN = "Sphinx of black quartz, judge my vow"
    }
}

private fun PixelMap.same(other: PixelMap): Boolean = width == other.width && height == other.height &&
    (0 until height).all { y -> (0 until width).all { x -> this[x, y] == other[x, y] } }

private fun PixelMap.contains(color: Color): Boolean {
    for (y in 0 until height) for (x in 0 until width) if (this[x, y] == color) return true
    return false
}
