package tv.telvy.core.designsystem

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.PointerType
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.input.InputMode
import tv.telvy.core.designsystem.input.InputModeState
import kotlin.test.Test
import kotlin.test.assertEquals

class InputModeTest {
    /** AC-5 */
    @Test
    fun ac5DefaultModePerDevice() {
        assertEquals(InputMode.Remote, InputMode.defaultFor(DeviceType.Tv))
        assertEquals(InputMode.Touch, InputMode.defaultFor(DeviceType.Phone))
        assertEquals(InputMode.Mouse, InputMode.defaultFor(DeviceType.Desktop))
    }

    /** AC-6 */
    @Test
    fun ac6PointerTypesSwitchMode() {
        val state = InputModeState(InputMode.Remote)
        state.onPointerInput(PointerType.Touch)
        assertEquals(InputMode.Touch, state.current)
        state.onPointerInput(PointerType.Mouse)
        assertEquals(InputMode.Mouse, state.current)
        state.onPointerInput(PointerType.Stylus)
        assertEquals(InputMode.Touch, state.current)
    }

    /** AC-6 */
    @Test
    fun ac6NavigationKeysSwitchToRemote() {
        listOf(
            Key.DirectionUp,
            Key.DirectionDown,
            Key.DirectionLeft,
            Key.DirectionRight,
            Key.Enter,
            Key.DirectionCenter,
        ).forEach { key ->
            val state = InputModeState(InputMode.Touch)
            state.onKeyInput(key)
            assertEquals(InputMode.Remote, state.current, "$key")
        }
    }

    /** AC-6 */
    @Test
    fun ac6LetterKeyDoesNotChangeMode() {
        val state = InputModeState(InputMode.Mouse)
        state.onKeyInput(Key.A)
        assertEquals(InputMode.Mouse, state.current)
    }
}
