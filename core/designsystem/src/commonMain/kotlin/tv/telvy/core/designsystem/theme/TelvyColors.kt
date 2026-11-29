package tv.telvy.core.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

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
)

/** Default palette: dark, suited for TV and video content. */
public fun darkTelvyColors(): TelvyColors = DarkColors

public fun lightTelvyColors(): TelvyColors = LightColors

private val DarkColors = TelvyColors(
    background = Color(0xFF0F0F12),
    onBackground = Color(0xFFF1F1F3),
    surface = Color(0xFF1B1B20),
    onSurface = Color(0xFFF1F1F3),
    surfaceVariant = Color(0xFF2A2A31),
    onSurfaceVariant = Color(0xFFBDBDC6),
    primary = Color(0xFFFF5A4E),
    onPrimary = Color(0xFF1A0503),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF3B0A06),
    focusRing = Color(0xFFFFFFFF),
    scrim = Color(0x99000000),
)

private val LightColors = TelvyColors(
    background = Color(0xFFFAFAFC),
    onBackground = Color(0xFF16161A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF16161A),
    surfaceVariant = Color(0xFFE8E8EE),
    onSurfaceVariant = Color(0xFF4A4A55),
    primary = Color(0xFFD32F2F),
    onPrimary = Color(0xFFFFFFFF),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    focusRing = Color(0xFF16161A),
    scrim = Color(0x66000000),
)
