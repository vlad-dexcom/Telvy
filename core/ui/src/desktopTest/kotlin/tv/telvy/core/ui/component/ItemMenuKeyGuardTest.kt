package tv.telvy.core.ui.component

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.ui.screen
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * account-switcher §3.4 (reviewer nit on #79): the held item-menu key is per window ([ModalStack]), and
 * [itemMenuKeyGuard] is the public hook that swallows the held OK's repeats and KeyUp on the opened layer.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class ItemMenuKeyGuardTest {
    private fun down(key: Key) = KeyEvent(key, KeyEventType.KeyDown)

    private fun up(key: Key) = KeyEvent(key, KeyEventType.KeyUp)

    /** AC-18: a held OK in one window never swallows an OK press in another window. */
    @Test
    fun ac18HeldKeyIsPerWindow() = runComposeUiTest {
        val first = ModalStack()
        val second = ModalStack()
        val item = FocusRequester()
        val button = FocusRequester()
        var opened = 0
        var clicked = 0
        screen(DeviceType.Tv) {
            Column {
                CompositionLocalProvider(LocalModalOpen provides first) {
                    Box(Modifier.size(40.dp).focusRequester(item).itemMenu { opened++ }.focusable())
                }
                CompositionLocalProvider(LocalModalOpen provides second) {
                    Box(Modifier.itemMenuKeyGuard()) {
                        TelvyButton(onClick = { clicked++ }, modifier = Modifier.focusRequester(button)) {
                            TelvyText("Other window")
                        }
                    }
                }
            }
        }
        runOnIdle { item.requestFocus() }
        onRoot().performKeyPress(down(Key.DirectionCenter))
        mainClock.advanceTimeBy(LongPressMillis)
        waitForIdle()
        assertEquals(1, opened, "the held OK opened the first window's menu")

        runOnIdle { button.requestFocus() }
        onRoot().performKeyPress(down(Key.DirectionCenter))
        onRoot().performKeyPress(up(Key.DirectionCenter))
        waitForIdle()
        assertEquals(1, clicked, "the second window's OK press is not swallowed")
    }

    /** AC-18: on the opened layer the held OK's repeats and KeyUp activate nothing; the next press does. */
    @Test
    fun ac18GuardSwallowsTheHeldKeyOnly() = runComposeUiTest {
        val item = FocusRequester()
        val button = FocusRequester()
        var clicked = 0
        screen(DeviceType.Tv) {
            Column {
                Box(Modifier.size(40.dp).focusRequester(item).itemMenu { button.requestFocus() }.focusable())
                Box(Modifier.itemMenuKeyGuard()) {
                    TelvyButton(onClick = { clicked++ }, modifier = Modifier.focusRequester(button)) {
                        TelvyText("Row")
                    }
                }
            }
        }
        runOnIdle { item.requestFocus() }
        onRoot().performKeyPress(down(Key.DirectionCenter))
        mainClock.advanceTimeBy(LongPressMillis)
        waitForIdle()
        repeat(3) { onRoot().performKeyPress(down(Key.DirectionCenter)) }
        onRoot().performKeyPress(up(Key.DirectionCenter))
        waitForIdle()
        assertEquals(0, clicked, "the held OK's repeats and KeyUp are swallowed")

        onRoot().performKeyPress(down(Key.DirectionCenter))
        onRoot().performKeyPress(up(Key.DirectionCenter))
        waitForIdle()
        assertEquals(1, clicked, "a fresh press activates the row")
    }

    private companion object {
        const val LongPressMillis = 1_000L
    }
}
