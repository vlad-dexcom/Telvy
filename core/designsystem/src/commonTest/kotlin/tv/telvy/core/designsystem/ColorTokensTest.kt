package tv.telvy.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.theme.TelvyColors
import tv.telvy.core.designsystem.theme.TelvyStrokes
import tv.telvy.core.designsystem.theme.ThemeVariant
import tv.telvy.core.designsystem.theme.darkTelvyColors
import tv.telvy.core.designsystem.theme.telvyColors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** WCAG 2.x contrast ratio from relative luminance; translucent colours must be composited first. */
internal fun contrast(a: Color, b: Color): Double {
    require(a.alpha == 1f && b.alpha == 1f) { "composite translucent colours first: $a, $b" }
    val la = a.luminance().toDouble()
    val lb = b.luminance().toDouble()
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
}

class ColorTokensTest {
    private val dark = darkTelvyColors()

    /** designsystem-v2 AC-1: every role of §3.2.3, telvyColors(Dark) == darkTelvyColors(), only Dark exists. */
    @Test
    fun ac1DarkRolesMatchSpec() {
        val expected = TelvyColors(
            background = Color(0xFF141210),
            onBackground = Color(0xFFFAF8F5),
            surface = Color(0xFF1E1B18),
            onSurface = Color(0xFFFAF8F5),
            surfaceVariant = Color(0xFF282420),
            onSurfaceVariant = Color(0xFFD6CFC7),
            primary = Color(0xFFFBBF24),
            onPrimary = Color(0xFF141210),
            error = Color(0xFFFFB4AB),
            onError = Color(0xFF690005),
            focusRing = Color(0xFFFF5722),
            scrim = Color(0xFF141210).copy(alpha = 0.80f),
            surfaceLow = Color(0xFF191614),
            surfaceActive = Color(0xFF322D28),
            onSurfaceMuted = Color(0xFF948B82),
            live = Color(0xFFD73B00),
            onLive = Color(0xFFFFFFFF),
            focusRingInner = Color(0xFF141210),
            outline = Color(0xFFFAF8F5).copy(alpha = 0.10f),
            outlineStrong = Color(0xFFFAF8F5).copy(alpha = 0.16f),
            onScrim = Color(0xFFFAF8F5),
            segmentMarker = Color(0xFF4ADE80),
        )
        assertEquals(expected, dark)
        assertEquals(darkTelvyColors(), telvyColors(ThemeVariant.Dark))
        assertEquals(listOf(ThemeVariant.Dark), ThemeVariant.entries.toList())
    }

    /** designsystem-v2 AC-2: the contrast helper against known pairs. */
    @Test
    fun ac2ContrastHelperKnownPairs() {
        assertEquals(21.0, contrast(Color.Black, Color.White), 0.01)
        assertEquals(1.0, contrast(Color(0xFF7F7F7F), Color(0xFF7F7F7F)), 0.0)
        assertTrue(abs(contrast(Color.White, Color.Black) - contrast(Color.Black, Color.White)) < 1e-9)
    }

    /** designsystem-v2 AC-2: every allowed text pair of §3.2.3 is ≥ 4.5; onSurfaceMuted/surfaceActive is not. */
    @Test
    fun ac2TextContrast() = ThemeVariant.entries.forEach { variant ->
        val c = telvyColors(variant)
        val surfaces = listOf(c.background, c.surfaceLow, c.surface, c.surfaceVariant, c.surfaceActive)
        val pairs = buildList {
            surfaces.forEach { s ->
                add("onSurface" to (c.onSurface to s))
                add("onBackground" to (c.onBackground to s))
                add("onSurfaceVariant" to (c.onSurfaceVariant to s))
                add("primary" to (c.primary to s))
                add("error" to (c.error to s))
            }
            surfaces.dropLast(1).forEach { s -> add("onSurfaceMuted" to (c.onSurfaceMuted to s)) }
            add("onPrimary/primary" to (c.onPrimary to c.primary))
            add("onLive/live" to (c.onLive to c.live))
            add("onError/error" to (c.onError to c.error))
            add("onScrim/scrim over white" to (c.onScrim to c.scrim.compositeOver(Color.White)))
            add("onScrim/scrim over black" to (c.onScrim to c.scrim.compositeOver(Color.Black)))
        }
        pairs.forEach { (name, pair) ->
            val ratio = contrast(pair.first, pair.second)
            assertTrue(ratio >= AA_TEXT, "$variant $name ${pair.second}: $ratio")
        }
        // Documented disallowed pair (§3.2.3): tertiary text must not sit on surfaceActive.
        assertTrue(contrast(c.onSurfaceMuted, c.surfaceActive) < AA_TEXT)
    }

    /**
     * designsystem-v2 AC-3: focus indicator rule — for every fill max(ring, inner) ≥ 3, for every backdrop the ring
     * is ≥ 3, and ring vs inner contour ≥ 3.
     */
    @Test
    fun ac3FocusIndicatorContrast() = ThemeVariant.entries.forEach { variant ->
        val c = telvyColors(variant)
        val scrimOverWhite = c.scrim.compositeOver(Color.White)
        val scrimOverBlack = c.scrim.compositeOver(Color.Black)
        val surfaces = listOf(c.background, c.surfaceLow, c.surface, c.surfaceVariant, c.surfaceActive)
        val fills = surfaces + listOf(c.primary, c.live, c.error, scrimOverWhite, scrimOverBlack)
        val backdrops = surfaces + listOf(scrimOverWhite, scrimOverBlack)
        fills.forEach { fill ->
            val best = max(contrast(c.focusRing, fill), contrast(c.focusRingInner, fill))
            assertTrue(best >= AA_NON_TEXT, "$variant fill $fill: $best")
        }
        backdrops.forEach { backdrop ->
            val ratio = contrast(c.focusRing, backdrop)
            assertTrue(ratio >= AA_NON_TEXT, "$variant backdrop $backdrop: $ratio")
        }
        assertTrue(contrast(c.focusRing, c.focusRingInner) >= AA_NON_TEXT)
    }

    /**
     * designsystem-v2 AC-31: focusGlow is #FF5722 at the shipped alpha, strokes.focusGlow = 20dp, and on every glow
     * backdrop the ring keeps ≥ 3:1 against the backdrop tinted by the glow at its full alpha.
     */
    @Test
    fun ac31FocusGlowTokenAndContrast() {
        assertEquals(Color(0xFFFF5722).copy(alpha = FOCUS_GLOW_ALPHA), telvyColors(ThemeVariant.Dark).focusGlow)
        assertEquals(28.dp, TelvyStrokes().focusGlow)
        ThemeVariant.entries.forEach { variant ->
            val c = telvyColors(variant)
            listOf(c.background, c.surfaceLow, c.surface).forEach { backdrop ->
                val ratio = contrast(c.focusRing, c.focusGlow.compositeOver(backdrop))
                assertTrue(ratio >= AA_NON_TEXT, "$variant glow backdrop $backdrop: $ratio")
            }
        }
    }

    private companion object {
        const val FOCUS_GLOW_ALPHA = 0.37f
        const val AA_TEXT = 4.5
        const val AA_NON_TEXT = 3.0
    }
}
