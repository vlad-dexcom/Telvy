package tv.telvy.core.designsystem.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import tv.telvy.core.designsystem.adaptive.AdaptiveInfo
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.rememberDeviceType
import tv.telvy.core.designsystem.focus.dpadNavigation
import tv.telvy.core.designsystem.input.LocalInputMode
import tv.telvy.core.designsystem.input.rememberInputModeState
import tv.telvy.core.designsystem.input.trackInputMode

internal val LocalTelvyColors = staticCompositionLocalOf { darkTelvyColors() }
internal val LocalTelvyTypography = staticCompositionLocalOf { telvyTypography(DeviceType.Phone) }
internal val LocalTelvyShapes = staticCompositionLocalOf { TelvyShapes() }
internal val LocalTelvySpacing = staticCompositionLocalOf { TelvySpacing() }

/** Color for text/icons on the nearest surface; [Color.Unspecified] in components resolves to it. */
internal val LocalContentColor = staticCompositionLocalOf { darkTelvyColors().onBackground }

public object TelvyTheme {
    public val colors: TelvyColors
        @Composable @ReadOnlyComposable
        get() = LocalTelvyColors.current

    public val typography: TelvyTypography
        @Composable @ReadOnlyComposable
        get() = LocalTelvyTypography.current

    public val shapes: TelvyShapes
        @Composable @ReadOnlyComposable
        get() = LocalTelvyShapes.current

    public val spacing: TelvySpacing
        @Composable @ReadOnlyComposable
        get() = LocalTelvySpacing.current
}

@Composable
public fun TelvyTheme(
    colors: TelvyColors = darkTelvyColors(),
    typography: TelvyTypography = telvyTypography(LocalAdaptiveInfo.current.deviceType),
    shapes: TelvyShapes = TelvyShapes(),
    spacing: TelvySpacing = TelvySpacing(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalTelvyColors provides colors,
        LocalTelvyTypography provides typography,
        LocalTelvyShapes provides shapes,
        LocalTelvySpacing provides spacing,
        LocalContentColor provides colors.onBackground,
        content = content,
    )
}

/**
 * App root used by app shells: measures the window → [LocalAdaptiveInfo], tracks [LocalInputMode],
 * installs `dpadNavigation`, applies [TelvyTheme] and the background color.
 */
@Composable
public fun TelvyRoot(
    deviceType: DeviceType = rememberDeviceType(),
    colors: TelvyColors = darkTelvyColors(),
    content: @Composable () -> Unit,
) {
    val inputModeState = rememberInputModeState(deviceType)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val adaptiveInfo = remember(deviceType, maxWidth, maxHeight) {
            AdaptiveInfo.of(deviceType, maxWidth, maxHeight)
        }
        CompositionLocalProvider(
            LocalAdaptiveInfo provides adaptiveInfo,
            LocalInputMode provides inputModeState.current,
        ) {
            TelvyTheme(colors = colors) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .trackInputMode(inputModeState)
                        .dpadNavigation()
                        .background(colors.background),
                ) {
                    content()
                }
            }
        }
    }
}
