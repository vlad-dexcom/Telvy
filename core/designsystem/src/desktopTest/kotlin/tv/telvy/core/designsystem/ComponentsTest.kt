package tv.telvy.core.designsystem

import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyCard
import tv.telvy.core.designsystem.component.TelvyChip
import tv.telvy.core.designsystem.component.TelvyError
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.TelvyRoot
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class ComponentsTest {
    private val isButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    /** AC-13: Enter and DirectionCenter click a focused button and card; a disabled button is not focusable. */
    @Test
    fun ac13KeyClicksAndDisabledButton() = runComposeUiTest {
        var buttonClicks = 0
        var cardClicks = 0
        var disabledClicks = 0
        setContent {
            TelvyRoot(deviceType = DeviceType.Tv) {
                Row {
                    TelvyButton(onClick = { buttonClicks++ }, Modifier.testTag("button")) { TelvyText("Play") }
                    TelvyCard(onClick = { cardClicks++ }, Modifier.testTag("card")) { TelvyText("Card") }
                    TelvyButton(onClick = { disabledClicks++ }, Modifier.testTag("disabled"), enabled = false) {
                        TelvyText("Off")
                    }
                }
            }
        }
        onNodeWithTag("button").requestFocus()
        press(Key.Enter)
        press(Key.DirectionCenter)
        assertEquals(2, buttonClicks)

        onNodeWithTag("card").requestFocus()
        press(Key.Enter)
        press(Key.DirectionCenter)
        assertEquals(2, cardClicks)

        onNodeWithTag("disabled").assert(SemanticsMatcher.keyNotDefined(SemanticsActions.RequestFocus))
        press(Key.DirectionRight)
        onNodeWithTag("card").assertIsFocused()
        press(Key.Enter)
        onNodeWithTag("disabled").performClick()
        assertEquals(0, disabledClicks)
    }

    /** AC-21: button, card and chip expose Role.Button; the chip exposes its selected state. */
    @Test
    fun ac21AccessibilitySemantics() = runComposeUiTest {
        setContent {
            TelvyRoot(deviceType = DeviceType.Phone) {
                Row {
                    TelvyButton(onClick = {}, Modifier.testTag("button")) { TelvyText("Play") }
                    TelvyCard(onClick = {}, Modifier.testTag("card")) { TelvyText("Card") }
                    TelvyChip("On", selected = true, onClick = {}, Modifier.testTag("chipOn"))
                    TelvyChip("Off", selected = false, onClick = {}, Modifier.testTag("chipOff"))
                }
            }
        }
        onNodeWithTag("button").assert(isButton)
        onNodeWithTag("card").assert(isButton)
        onNodeWithTag("chipOn").assert(isButton).assertIsSelected()
        onNodeWithTag("chipOff").assert(isButton).assertIsNotSelected()
    }

    /** TelvyError shows the localized default message and retry label and calls onRetry. */
    @Test
    fun errorUsesLocalizedDefaults() = runComposeUiTest {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.ENGLISH)
        try {
            var retries = 0
            setContent { TelvyRoot(deviceType = DeviceType.Phone) { TelvyError(onRetry = { retries++ }) } }
            onNodeWithText("Something went wrong").assertExists()
            onNodeWithText("Retry").performClick()
            assertEquals(1, retries)
        } finally {
            Locale.setDefault(previous)
        }
    }
}
