package tv.telvy.core.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.focus.DpadDirection
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.dpadFocusTrap
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyRoot
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class FocusSystemTest {
    private val gap = Arrangement.spacedBy(16.dp)
    private val rows = 2
    private val columns = 3

    private fun grid(test: ComposeUiTest) = test.setContent {
        TelvyRoot(deviceType = DeviceType.Desktop) {
            Column(verticalArrangement = gap) {
                repeat(rows) { row ->
                    Row(horizontalArrangement = gap) { repeat(columns) { col -> TestCard("r${row}c$col") } }
                }
            }
        }
    }

    /** AC-8: arrow keys move focus to the adjacent card in a 2×3 grid. */
    @Test
    fun ac8ArrowKeysMoveFocusInGrid() = runComposeUiTest {
        grid(this)
        onNodeWithTag("r0c0").requestFocus()
        press(Key.DirectionRight)
        onNodeWithTag("r0c1").assertIsFocused()
        press(Key.DirectionDown)
        onNodeWithTag("r1c1").assertIsFocused()
        press(Key.DirectionLeft)
        onNodeWithTag("r1c0").assertIsFocused()
        press(Key.DirectionUp)
        onNodeWithTag("r0c0").assertIsFocused()
    }

    /** AC-9: at a grid edge a key with no target keeps focus on the current card. */
    @Test
    fun ac9EdgeKeepsFocus() = runComposeUiTest {
        grid(this)
        onNodeWithTag("r0c0").requestFocus()
        press(Key.DirectionLeft)
        onNodeWithTag("r0c0").assertIsFocused()
        press(Key.DirectionUp)
        onNodeWithTag("r0c0").assertIsFocused()
        onNodeWithTag("r1c2").requestFocus()
        press(Key.DirectionRight)
        onNodeWithTag("r1c2").assertIsFocused()
        press(Key.DirectionDown)
        onNodeWithTag("r1c2").assertIsFocused()
    }

    private fun restoreLayout(test: ComposeUiTest, restoreFocus: Boolean) = test.setContent {
        TelvyRoot(deviceType = DeviceType.Desktop) {
            Column(verticalArrangement = gap) {
                Row(Modifier.dpadFocusGroup(restoreFocus), horizontalArrangement = gap) {
                    repeat(columns) { TestCard("a$it") }
                }
                Row(Modifier.dpadFocusGroup(restoreFocus), horizontalArrangement = gap) { TestCard("b0") }
            }
        }
    }

    /** AC-10: re-entering a restoring group focuses its last focused child. */
    @Test
    fun ac10FocusGroupRestoresLastFocused() = runComposeUiTest {
        restoreLayout(this, restoreFocus = true)
        onNodeWithTag("a2").requestFocus()
        press(Key.DirectionDown)
        onNodeWithTag("b0").assertIsFocused()
        press(Key.DirectionUp)
        onNodeWithTag("a2").assertIsFocused()
    }

    /** AC-10: without restore the geometrically closest card is focused. */
    @Test
    fun ac10WithoutRestoreClosestIsFocused() = runComposeUiTest {
        restoreLayout(this, restoreFocus = false)
        onNodeWithTag("a2").requestFocus()
        press(Key.DirectionDown)
        onNodeWithTag("b0").assertIsFocused()
        press(Key.DirectionUp)
        onNodeWithTag("a0").assertIsFocused()
    }

    /** AC-11: a Left trap keeps focus inside on Left, Right still leaves. */
    @Test
    fun ac11FocusTrap() = runComposeUiTest {
        setContent {
            TelvyRoot(deviceType = DeviceType.Desktop) {
                Row(horizontalArrangement = gap) {
                    TestCard("outsideLeft")
                    Row(Modifier.dpadFocusTrap(DpadDirection.Left), horizontalArrangement = gap) {
                        TestCard("in0")
                        TestCard("in1")
                    }
                    TestCard("outsideRight")
                }
            }
        }
        onNodeWithTag("in0").requestFocus()
        press(Key.DirectionLeft)
        onNodeWithTag("in0").assertIsFocused()
        press(Key.DirectionRight)
        onNodeWithTag("in1").assertIsFocused()
        press(Key.DirectionRight)
        onNodeWithTag("outsideRight").assertIsFocused()
    }

    /** AC-12: Left/Right in a focused text field move the cursor, not focus. */
    @Test
    fun ac12TextFieldKeepsArrowKeys() = runComposeUiTest {
        var value by mutableStateOf(TextFieldValue("abc", selection = TextRange(1)))
        setContent {
            TelvyRoot(deviceType = DeviceType.Desktop) {
                Row(horizontalArrangement = gap) {
                    TestCard("left")
                    BasicTextField(
                        value = value,
                        onValueChange = { value = it },
                        modifier = Modifier.width(120.dp).testTag("field"),
                    )
                    TestCard("right")
                }
            }
        }
        onNodeWithTag("field").requestFocus()
        press(Key.DirectionLeft)
        onNodeWithTag("field").assertIsFocused()
        assertEquals(TextRange(0), value.selection)
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        onNodeWithTag("field").assertIsFocused()
        assertEquals(TextRange(2), value.selection)
    }

    /** AC-14: initialFocus focuses its element after the first composition. */
    @Test
    fun ac14InitialFocus() = runComposeUiTest {
        setContent {
            TelvyRoot(deviceType = DeviceType.Desktop) {
                val requester = remember { FocusRequester() }
                Row(horizontalArrangement = gap) {
                    TestCard("first")
                    TestCard("second", Modifier.initialFocus(requester))
                }
            }
        }
        waitForIdle()
        onNodeWithTag("second").assertIsFocused()
    }
}
