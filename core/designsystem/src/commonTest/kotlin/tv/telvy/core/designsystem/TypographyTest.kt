package tv.telvy.core.designsystem

import androidx.compose.ui.text.TextStyle
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyTypography
import tv.telvy.core.designsystem.theme.telvyTypography
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TypographyTest {
    private fun TelvyTypography.styles(): List<TextStyle> = listOf(
        displayLarge,
        headlineMedium,
        titleLarge,
        titleMedium,
        bodyLarge,
        bodyMedium,
        labelLarge,
        labelMedium,
    )

    /** AC-16: TV sizes are strictly larger for every style; phone and desktop share the base scale. */
    @Test
    fun ac16TvTypographyIsLarger() {
        val tv = telvyTypography(DeviceType.Tv).styles()
        val phone = telvyTypography(DeviceType.Phone).styles()
        tv.zip(phone).forEach { (tvStyle, phoneStyle) ->
            assertTrue(tvStyle.fontSize.value > phoneStyle.fontSize.value, "$tvStyle vs $phoneStyle")
        }
        assertEquals(telvyTypography(DeviceType.Phone), telvyTypography(DeviceType.Desktop))
    }
}
