package tv.telvy.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.input.InputMode
import tv.telvy.core.designsystem.input.LocalInputMode
import tv.telvy.core.designsystem.theme.TelvyRoot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class InputModeUiTest {
    /** AC-7: injected key / mouse / touch events update LocalInputMode and still reach their target. */
    @Test
    fun ac7EventsUpdateInputModeWithoutBeingConsumed() = runComposeUiTest {
        var mode: InputMode? = null
        val keys = mutableListOf<Key>()
        var mouseMoves = 0
        var clicks = 0
        setContent {
            TelvyRoot(deviceType = DeviceType.Phone) {
                mode = LocalInputMode.current
                Column {
                    TestCard(
                        "keyTarget",
                        Modifier.onKeyEvent {
                            if (it.type == KeyEventType.KeyDown) keys += it.key
                            false
                        },
                    )
                    Box(
                        Modifier.size(80.dp).background(Color.Gray).testTag("pointerTarget")
                            .pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        if (awaitPointerEvent().type == PointerEventType.Move) mouseMoves++
                                    }
                                }
                            }
                            .clickable { clicks++ },
                    )
                }
            }
        }
        assertEquals(InputMode.Touch, mode)

        onNodeWithTag("keyTarget").requestFocus()
        press(Key.DirectionDown)
        assertEquals(InputMode.Remote, mode)
        assertEquals(listOf(Key.DirectionDown), keys)

        onNodeWithTag("pointerTarget").performMouseInput {
            moveTo(center)
            moveBy(Offset(2f, 2f))
        }
        waitForIdle()
        assertEquals(InputMode.Mouse, mode)
        assertTrue(mouseMoves > 0)

        onNodeWithTag("pointerTarget").performTouchInput {
            down(center)
            up()
        }
        waitForIdle()
        assertEquals(InputMode.Touch, mode)
        assertEquals(1, clicks)
    }
}
