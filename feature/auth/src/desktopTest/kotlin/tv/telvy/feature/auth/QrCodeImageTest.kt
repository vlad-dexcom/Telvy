package tv.telvy.feature.auth

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.theme.TelvyColors
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.darkTelvyColors
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class QrCodeImageTest {
    private val qr = QrEncoder.Default.encode("https://www.google.com/device?user_code=ABCD-EFGH")

    /**
     * AC-34: dark modules black, light modules and a 4-module quiet zone white, under any theme.
     * designsystem-v2 AC-29/AC-30: checked under dark and a synthetic palette instead of the removed
     * `lightTelvyColors()`. The synthetic palette replaces only the roles a QR code could plausibly pick up
     * (background, surfaces, content colours, primary, onScrim) with colours far from black and white; the other
     * roles keep their dark values.
     */
    @Test
    fun ac34QrPixelsIgnoreTheTheme() {
        listOf(syntheticColors(), darkTelvyColors()).forEach { colors -> assertQrPixels(colors) }
    }

    private fun syntheticColors(): TelvyColors = darkTelvyColors().copy(
        background = Color.Magenta,
        onBackground = Color.Cyan,
        surface = Color.Blue,
        onSurface = Color.Yellow,
        surfaceVariant = Color.Red,
        onSurfaceVariant = Color.Green,
        primary = Color.DarkGray,
        onPrimary = Color.LightGray,
        onScrim = Color.Red,
        surfaceLow = Color.Green,
        surfaceActive = Color.Cyan,
    )

    private fun assertQrPixels(colors: TelvyColors) = runComposeUiTest {
        val scale = 4
        val side = (qr.size + 2 * QrQuietZone) * scale
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                TelvyTheme(colors = colors) {
                    QrCodeImage(qr, "QR", Modifier.size(side.dp).testTag("qr"))
                }
            }
        }
        val pixels = onNodeWithTag("qr").captureToImage().toPixelMap()
        assertEquals(side, pixels.width)
        for (my in -QrQuietZone until qr.size + QrQuietZone) {
            for (mx in -QrQuietZone until qr.size + QrQuietZone) {
                val dark = mx in 0 until qr.size && my in 0 until qr.size && qr[mx, my]
                val px = (mx + QrQuietZone) * scale
                val py = (my + QrQuietZone) * scale
                listOf(px to py, px + scale - 1 to py + scale - 1, px + 1 to py + 2).forEach { (x, y) ->
                    assertEquals(if (dark) Color.Black else Color.White, pixels[x, y], "module ($mx, $my) at ($x, $y)")
                }
            }
        }
    }
}
