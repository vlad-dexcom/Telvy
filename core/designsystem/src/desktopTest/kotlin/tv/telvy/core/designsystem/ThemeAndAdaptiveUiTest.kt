package tv.telvy.core.designsystem

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.AdaptiveInfo
import tv.telvy.core.designsystem.adaptive.AdaptiveScaffold
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.NavigationLayout
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass
import tv.telvy.core.designsystem.input.InputMode
import tv.telvy.core.designsystem.input.LocalInputMode
import tv.telvy.core.designsystem.theme.TelvyColors
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.TelvyTypography
import tv.telvy.core.designsystem.theme.telvyTypography
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

@OptIn(ExperimentalTestApi::class)
class ThemeAndAdaptiveUiTest {
    /**
     * AC-16: TelvyTheme exposes the provided colors and typography via TelvyTheme.*.
     * designsystem-v2 AC-30: uses the AC-4 synthetic palette instead of the removed `lightTelvyColors()`.
     */
    @Test
    fun ac16ThemeExposesProvidedValues() = runComposeUiTest {
        val colors = syntheticTelvyColors().copy(primary = Color.Magenta)
        val typography = telvyTypography(DeviceType.Tv)
        var seenColors: TelvyColors? = null
        var seenTypography: TelvyTypography? = null
        setContent {
            TelvyTheme(colors = colors, typography = typography) {
                seenColors = TelvyTheme.colors
                seenTypography = TelvyTheme.typography
            }
        }
        assertSame(colors, seenColors)
        assertSame(typography, seenTypography)
    }

    /** AC-22: outside TelvyRoot the locals default to a compact phone with Touch input. */
    @Test
    fun ac22DefaultsOutsideRoot() = runComposeUiTest {
        var info: AdaptiveInfo? = null
        var mode: InputMode? = null
        setContent {
            info = LocalAdaptiveInfo.current
            mode = LocalInputMode.current
        }
        assertEquals(AdaptiveInfo.of(DeviceType.Phone, 360.dp, 640.dp), info)
        assertEquals(InputMode.Touch, mode)
    }

    /** AC-22: TelvyRoot measures the window into LocalAdaptiveInfo and AdaptiveScaffold follows it. */
    @Test
    fun ac22RootProvidesMeasuredAdaptiveInfo() = runComposeUiTest {
        var info: AdaptiveInfo? = null
        var navigation: NavigationLayout? = null
        var mode: InputMode? = null
        setContent {
            TelvyRoot(deviceType = DeviceType.Tv) {
                info = LocalAdaptiveInfo.current
                mode = LocalInputMode.current
                AdaptiveScaffold(navigation = { navigation = it }) { Empty() }
            }
        }
        assertEquals(DeviceType.Tv, info?.deviceType)
        assertEquals(WindowWidthSizeClass.Expanded, info?.windowSizeClass?.width)
        assertEquals(NavigationLayout.SideMenu, navigation)
        assertEquals(InputMode.Remote, mode)
    }

    @Composable
    private fun Empty() = androidx.compose.foundation.layout.Box(Modifier.size(1.dp))
}
