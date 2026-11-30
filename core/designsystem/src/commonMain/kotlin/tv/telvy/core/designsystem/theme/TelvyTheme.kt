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
internal val LocalTelvyStrokes = staticCompositionLocalOf { TelvyStrokes() }
internal val LocalTelvyMotion = staticCompositionLocalOf { TelvyMotion() }
internal val LocalTelvyStates = staticCompositionLocalOf { TelvyStates() }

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

    public val strokes: TelvyStrokes
        @Composable @ReadOnlyComposable
        get() = LocalTelvyStrokes.current

    public val motion: TelvyMotion
        @Composable @ReadOnlyComposable
        get() = LocalTelvyMotion.current

    public val states: TelvyStates
        @Composable @ReadOnlyComposable
        get() = LocalTelvyStates.current
}

@Suppress("LongParameterList") // Token sets fixed by the spec (designsystem-v2 §3.5).
@Composable
public fun TelvyTheme(
    colors: TelvyColors = darkTelvyColors(),
    typography: TelvyTypography = telvyTypography(LocalAdaptiveInfo.current.deviceType, rememberTelvyFontFamilies()),
    shapes: TelvyShapes = TelvyShapes(),
    spacing: TelvySpacing = TelvySpacing(),
    strokes: TelvyStrokes = TelvyStrokes(),
    motion: TelvyMotion = TelvyMotion(),
    states: TelvyStates = TelvyStates(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalTelvyColors provides colors,
        LocalTelvyTypography provides typography,
        LocalTelvyShapes provides shapes,
        LocalTelvySpacing provides spacing,
        LocalTelvyStrokes provides strokes,
        LocalTelvyMotion provides motion,
        LocalTelvyStates provides states,
        LocalContentColor provides colors.onBackground,
        content = content,
    )
}

/**
 * App root used by app shells: measures the window → [LocalAdaptiveInfo], tracks [LocalInputMode],
 * installs `dpadNavigation`, applies [TelvyTheme] (colours of [themeVariant], motion with
 * `reduced = rememberReducedMotion()`) and the background color.
 */
@Composable
public fun TelvyRoot(
    deviceType: DeviceType = rememberDeviceType(),
    themeVariant: ThemeVariant = ThemeVariant.Dark,
    colors: TelvyColors = telvyColors(themeVariant),
    content: @Composable () -> Unit,
) {
    val inputModeState = rememberInputModeState(deviceType)
    val reducedMotion = rememberReducedMotion()
    val motion = remember(reducedMotion) { TelvyMotion(reduced = reducedMotion) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val adaptiveInfo = remember(deviceType, maxWidth, maxHeight) {
            AdaptiveInfo.of(deviceType, maxWidth, maxHeight)
        }
        CompositionLocalProvider(
            LocalAdaptiveInfo provides adaptiveInfo,
            LocalInputMode provides inputModeState.current,
        ) {
            TelvyTheme(colors = colors, motion = motion) {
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
