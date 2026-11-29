package tv.telvy.core.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import tv.telvy.core.designsystem.adaptive.DeviceType

@Immutable
public data class TelvyTypography(
    val displayLarge: TextStyle,
    val headlineMedium: TextStyle,
    val titleLarge: TextStyle,
    val titleMedium: TextStyle,
    val bodyLarge: TextStyle,
    val bodyMedium: TextStyle,
    val labelLarge: TextStyle,
    val labelMedium: TextStyle,
)

/** TV scale is larger (10-foot UI); phone and desktop share the base scale. System fonts only. */
public fun telvyTypography(deviceType: DeviceType): TelvyTypography {
    val factor = if (deviceType == DeviceType.Tv) TvScale else 1f
    fun style(size: Int, lineHeight: Int, weight: FontWeight) = TextStyle(
        fontSize = (size * factor).sp,
        lineHeight = (lineHeight * factor).sp,
        fontWeight = weight,
        letterSpacing = TextUnit.Unspecified,
    )
    return TelvyTypography(
        displayLarge = style(size = 45, lineHeight = 52, weight = FontWeight.Normal),
        headlineMedium = style(size = 28, lineHeight = 36, weight = FontWeight.Normal),
        titleLarge = style(size = 22, lineHeight = 28, weight = FontWeight.Medium),
        titleMedium = style(size = 16, lineHeight = 24, weight = FontWeight.Medium),
        bodyLarge = style(size = 16, lineHeight = 24, weight = FontWeight.Normal),
        bodyMedium = style(size = 14, lineHeight = 20, weight = FontWeight.Normal),
        labelLarge = style(size = 14, lineHeight = 20, weight = FontWeight.Medium),
        labelMedium = style(size = 12, lineHeight = 16, weight = FontWeight.Medium),
    )
}

private const val TvScale = 1.25f
