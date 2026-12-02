package tv.telvy.core.designsystem.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.Font
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.inter_bold
import tv.telvy.core.resources.inter_regular
import tv.telvy.core.resources.inter_semibold
import tv.telvy.core.resources.manrope_bold
import tv.telvy.core.resources.manrope_extrabold
import tv.telvy.core.resources.manrope_semibold

@Immutable
public data class TelvyTypography(
    val displayLarge: TextStyle,
    val headlineMedium: TextStyle,
    val titleLarge: TextStyle,
    val titleMedium: TextStyle,
    val bodyLarge: TextStyle,
    val bodyMedium: TextStyle,
    val bodySmall: TextStyle,
    val labelLarge: TextStyle,
    val labelMedium: TextStyle,
    val labelSmall: TextStyle,
)

/** Heading (Manrope) and body (Inter) families (designsystem-v2 §3.3). */
@Immutable
public data class TelvyFontFamilies(val heading: FontFamily, val body: FontFamily) {
    public companion object {
        /** System fonts; used by pure unit tests and as the non-composable default. */
        public val System: TelvyFontFamilies =
            TelvyFontFamilies(heading = FontFamily.Default, body = FontFamily.Default)
    }
}

/** Manrope (heading) + Inter (body) from Compose resources of :core:resources. */
@Composable
public fun rememberTelvyFontFamilies(): TelvyFontFamilies {
    val interRegular = Font(Res.font.inter_regular, FontWeight.Normal)
    val interSemiBold = Font(Res.font.inter_semibold, FontWeight.SemiBold)
    val interBold = Font(Res.font.inter_bold, FontWeight.Bold)
    val manropeSemiBold = Font(Res.font.manrope_semibold, FontWeight.SemiBold)
    val manropeBold = Font(Res.font.manrope_bold, FontWeight.Bold)
    val manropeExtraBold = Font(Res.font.manrope_extrabold, FontWeight.ExtraBold)
    return remember(interRegular, interSemiBold, interBold, manropeSemiBold, manropeBold, manropeExtraBold) {
        TelvyFontFamilies(
            heading = FontFamily(manropeSemiBold, manropeBold, manropeExtraBold),
            body = FontFamily(interRegular, interSemiBold, interBold),
        )
    }
}

/**
 * TV scale is larger (10-foot UI, × [TvScale]); phone and desktop share the base scale. [fonts] defaults to system
 * fonts so this stays a pure function; `TelvyTheme` passes [rememberTelvyFontFamilies].
 */
public fun telvyTypography(
    deviceType: DeviceType,
    fonts: TelvyFontFamilies = TelvyFontFamilies.System,
): TelvyTypography {
    val factor = if (deviceType == DeviceType.Tv) TvScale else 1f
    fun style(family: FontFamily, weight: FontWeight, size: Int, lineHeight: Int) = TextStyle(
        fontFamily = family,
        fontWeight = weight,
        fontSize = (size * factor).sp,
        lineHeight = (lineHeight * factor).sp,
        letterSpacing = 0.sp,
    )
    val heading = fonts.heading
    val body = fonts.body
    return TelvyTypography(
        displayLarge = style(heading, FontWeight.ExtraBold, size = 45, lineHeight = 52),
        headlineMedium = style(heading, FontWeight.Bold, size = 28, lineHeight = 36),
        titleLarge = style(heading, FontWeight.Bold, size = 22, lineHeight = 28),
        // 1.25× (TV bug: 2-line card titles at 16/24, 20/30 on TV, read as two separate lines).
        titleMedium = style(heading, FontWeight.SemiBold, size = 16, lineHeight = 20),
        bodyLarge = style(body, FontWeight.Normal, size = 16, lineHeight = 24),
        bodyMedium = style(body, FontWeight.Normal, size = 14, lineHeight = 20),
        bodySmall = style(body, FontWeight.Normal, size = 12, lineHeight = 16),
        labelLarge = style(body, FontWeight.SemiBold, size = 14, lineHeight = 20),
        labelMedium = style(body, FontWeight.SemiBold, size = 12, lineHeight = 16),
        labelSmall = style(body, FontWeight.Bold, size = 12, lineHeight = 14),
    )
}

/** Tabular (fixed-width) digits: `fontFeatureSettings = "tnum"`. For durations, timecodes, counters. */
public fun TextStyle.tabularNumbers(): TextStyle = copy(fontFeatureSettings = "tnum")

private const val TvScale = 1.25f
