package tv.telvy.core.designsystem

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyFontFamilies
import tv.telvy.core.designsystem.theme.TelvyTypography
import tv.telvy.core.designsystem.theme.tabularNumbers
import tv.telvy.core.designsystem.theme.telvyTypography
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TypographyV2Test {
    // Distinct stand-ins for Manrope / Inter, so family assignments are checked without loading resources.
    private val fonts = TelvyFontFamilies(heading = FontFamily.Serif, body = FontFamily.Monospace)

    private data class Spec(val family: FontFamily, val weight: Int, val size: Float, val lineHeight: Float)

    private fun TelvyTypography.byName(): Map<String, TextStyle> = mapOf(
        "displayLarge" to displayLarge,
        "headlineMedium" to headlineMedium,
        "titleLarge" to titleLarge,
        "titleMedium" to titleMedium,
        "bodyLarge" to bodyLarge,
        "bodyMedium" to bodyMedium,
        "bodySmall" to bodySmall,
        "labelLarge" to labelLarge,
        "labelMedium" to labelMedium,
        "labelSmall" to labelSmall,
    )

    private val table = mapOf(
        "displayLarge" to Spec(fonts.heading, 800, 45f, 52f),
        "headlineMedium" to Spec(fonts.heading, 700, 28f, 36f),
        "titleLarge" to Spec(fonts.heading, 700, 22f, 28f),
        "titleMedium" to Spec(fonts.heading, 600, 16f, 20f),
        "bodyLarge" to Spec(fonts.body, 400, 16f, 24f),
        "bodyMedium" to Spec(fonts.body, 400, 14f, 20f),
        "bodySmall" to Spec(fonts.body, 400, 12f, 16f),
        "labelLarge" to Spec(fonts.body, 600, 14f, 20f),
        "labelMedium" to Spec(fonts.body, 600, 12f, 16f),
        "labelSmall" to Spec(fonts.body, 700, 12f, 14f),
    )

    /**
     * designsystem-v2 AC-6: Phone styles match §3.4 (family, weight, size, line height, letterSpacing 0); Desktop
     * equals Phone; TV is exactly × 1.25; minimum 12sp (Phone) / 15sp (TV).
     */
    @Test
    fun ac6TypographyScale() {
        val phone = telvyTypography(DeviceType.Phone, fonts).byName()
        val tv = telvyTypography(DeviceType.Tv, fonts).byName()
        assertEquals(telvyTypography(DeviceType.Phone, fonts), telvyTypography(DeviceType.Desktop, fonts))
        assertEquals(table.keys, phone.keys)
        table.forEach { (name, spec) ->
            val p = phone.getValue(name)
            assertEquals(spec.family, p.fontFamily, name)
            assertEquals(FontWeight(spec.weight), p.fontWeight, name)
            assertEquals(spec.size.sp, p.fontSize, name)
            assertEquals(spec.lineHeight.sp, p.lineHeight, name)
            assertEquals(0.sp, p.letterSpacing, name)
            val t = tv.getValue(name)
            assertEquals((spec.size * TV).sp, t.fontSize, name)
            assertEquals((spec.lineHeight * TV).sp, t.lineHeight, name)
            assertEquals(spec.family, t.fontFamily, name)
            assertEquals(FontWeight(spec.weight), t.fontWeight, name)
            assertEquals(0.sp, t.letterSpacing, name)
            assertTrue(p.fontSize.value >= 12f && t.fontSize.value >= 15f, name)
        }
    }

    /** designsystem-v2 AC-6: the default (system) families keep telvyTypography a pure function for tests. */
    @Test
    fun ac6DefaultFontsAreSystem() {
        assertEquals(telvyTypography(DeviceType.Phone, TelvyFontFamilies.System), telvyTypography(DeviceType.Phone))
        assertEquals(FontFamily.Default, TelvyFontFamilies.System.heading)
        assertEquals(FontFamily.Default, TelvyFontFamilies.System.body)
    }

    /** designsystem-v2 AC-8: tabularNumbers() sets fontFeatureSettings = "tnum". */
    @Test
    fun ac8TabularNumbersSetsTnum() {
        assertEquals("tnum", telvyTypography(DeviceType.Phone).labelMedium.tabularNumbers().fontFeatureSettings)
    }

    private companion object {
        const val TV = 1.25f
    }
}
