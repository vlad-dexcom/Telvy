package tv.telvy.core.designsystem.input

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import tv.telvy.core.designsystem.adaptive.DefaultAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.DeviceType

public enum class InputMode {
    Touch,
    Mouse,

    /** D-pad remote or keyboard navigation. */
    Remote,
    ;

    public companion object {
        /** Tv → [Remote], Phone → [Touch], Desktop → [Mouse]. */
        public fun defaultFor(deviceType: DeviceType): InputMode = when (deviceType) {
            DeviceType.Tv -> Remote
            DeviceType.Phone -> Touch
            DeviceType.Desktop -> Mouse
        }
    }
}

/** The last used input mode; snapshot-state backed so readers recompose when it changes. */
@Stable
public class InputModeState(initial: InputMode) {
    public var current: InputMode by mutableStateOf(initial)
        private set

    /** Touch/Stylus/Eraser → [InputMode.Touch], Mouse → [InputMode.Mouse]; unknown pointers are ignored. */
    public fun onPointerInput(type: PointerType) {
        when (type) {
            PointerType.Touch, PointerType.Stylus, PointerType.Eraser -> current = InputMode.Touch
            PointerType.Mouse -> current = InputMode.Mouse
        }
    }

    /** Navigation keys → [InputMode.Remote]; other keys (e.g. typing) are ignored. */
    public fun onKeyInput(key: Key) {
        if (key.isNavigationKey()) current = InputMode.Remote
    }
}

private val NavigationKeys = setOf(
    Key.DirectionUp,
    Key.DirectionDown,
    Key.DirectionLeft,
    Key.DirectionRight,
    Key.DirectionCenter,
    Key.Enter,
    Key.NumPadEnter,
    Key.Tab,
)

/** Navigation keys: D-pad/arrow directions, DirectionCenter, Enter, NumPadEnter, Tab. */
public fun Key.isNavigationKey(): Boolean = this in NavigationKeys

@Composable
public fun rememberInputModeState(deviceType: DeviceType): InputModeState =
    remember(deviceType) { InputModeState(InputMode.defaultFor(deviceType)) }

/** Provided by `TelvyRoot`; outside it defaults to the mode of the default (phone) layout, i.e. [InputMode.Touch]. */
public val LocalInputMode: ProvidableCompositionLocal<InputMode> =
    compositionLocalOf { InputMode.defaultFor(DefaultAdaptiveInfo.deviceType) }

/** Observes (never consumes) pointer events and key events of the subtree and updates [state]. */
public fun Modifier.trackInputMode(state: InputModeState): Modifier = this
    .pointerInput(state) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.firstOrNull()?.let { state.onPointerInput(it.type) }
            }
        }
    }
    .onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown) state.onKeyInput(event.key)
        false
    }
