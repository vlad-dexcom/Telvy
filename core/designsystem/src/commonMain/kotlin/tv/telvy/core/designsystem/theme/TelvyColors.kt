package tv.telvy.core.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/** Extension point for future themes. Adding `Light` = a new entry + a palette mapping; no component changes. */
public enum class ThemeVariant { Dark }

/**
 * Semantic colour roles (designsystem-v2 §3.2.3). Components and screens read only these, never [TelvyPalette].
 * Pairs that must not be combined: [onSurfaceMuted] on [surfaceActive] or [scrim] (below WCAG AA).
 */
@Immutable
public data class TelvyColors(
    val background: Color,
    val onBackground: Color,
    val surface: Color,
    val onSurface: Color,
    val surfaceVariant: Color,
    val onSurfaceVariant: Color,
    val primary: Color,
    val onPrimary: Color,
    val error: Color,
    val onError: Color,
    val focusRing: Color,
    val scrim: Color,
    val surfaceLow: Color,
    val surfaceActive: Color,
    val onSurfaceMuted: Color,
    val live: Color,
    val onLive: Color,
    val focusRingInner: Color,
    val outline: Color,
    val outlineStrong: Color,
    val onScrim: Color,
    val segmentMarker: Color,
    /** Peak colour of the focus glow behind focused TV cards (designsystem-v2 §3.7.1); decorative. */
    val focusGlow: Color = TelvyPalette.Vermilion500.copy(alpha = FocusGlowAlpha),
)

/** Semantic colours for [variant]. `telvyColors(Dark) == darkTelvyColors()`. */
public fun telvyColors(variant: ThemeVariant): TelvyColors = when (variant) {
    ThemeVariant.Dark -> DarkColors
}

/** Default palette: Ember Sunset dark, suited for TV and video content. */
public fun darkTelvyColors(): TelvyColors = DarkColors

/** Primitive palette (designsystem-v2 §3.2.2): raw named colours, mapped to roles per [ThemeVariant] only. */
internal object TelvyPalette {
    val Amber950 = Color(0xFF141210)
    val Amber900 = Color(0xFF191614)
    val Amber850 = Color(0xFF1E1B18)
    val Amber800 = Color(0xFF282420)
    val Amber750 = Color(0xFF322D28)
    val Ember700 = Color(0xFFD73B00)
    val Rose950 = Color(0xFF690005)
    val White = Color(0xFFFFFFFF)
    val Stone50 = Color(0xFFFAF8F5)
    val Stone200 = Color(0xFFD6CFC7)
    val Stone400 = Color(0xFF948B82)
    val Gold400 = Color(0xFFFBBF24)
    val Vermilion500 = Color(0xFFFF5722)
    val Rose200 = Color(0xFFFFB4AB)
    val Green400 = Color(0xFF4ADE80)
}

private const val OutlineAlpha = 0.10f
private const val OutlineStrongAlpha = 0.16f
private const val ScrimAlpha = 0.80f
private const val FocusGlowAlpha = 0.37f

private val DarkColors = with(TelvyPalette) {
    TelvyColors(
        background = Amber950,
        onBackground = Stone50,
        surface = Amber850,
        onSurface = Stone50,
        surfaceVariant = Amber800,
        onSurfaceVariant = Stone200,
        primary = Gold400,
        onPrimary = Amber950,
        error = Rose200,
        onError = Rose950,
        focusRing = Vermilion500,
        scrim = Amber950.copy(alpha = ScrimAlpha),
        surfaceLow = Amber900,
        surfaceActive = Amber750,
        onSurfaceMuted = Stone400,
        live = Ember700,
        onLive = White,
        focusRingInner = Amber950,
        outline = Stone50.copy(alpha = OutlineAlpha),
        outlineStrong = Stone50.copy(alpha = OutlineStrongAlpha),
        onScrim = Stone50,
        segmentMarker = Green400,
        focusGlow = Vermilion500.copy(alpha = FocusGlowAlpha),
    )
}
