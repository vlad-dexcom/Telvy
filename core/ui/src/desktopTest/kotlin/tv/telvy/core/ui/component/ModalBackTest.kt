package tv.telvy.core.ui.component

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.ui.screen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * screens-restyle §3.1 "Platform Back" (AC-3 for a Back that is not a key event): `ModalStack.handleBack` applies the
 * top layer's guard and dismiss rules and consumes Back while a layer is shown.
 */
@OptIn(ExperimentalTestApi::class)
class ModalBackTest {
    @Test
    fun ac3HandleBackRespectsTheGuardAndOnlyTheTopLayerActs() = runComposeUiTest {
        val stack = ModalStack()
        var lower by mutableStateOf(false)
        var upper by mutableStateOf(false)
        var lowerDismissals = 0
        var upperDismissals = 0
        mainClock.autoAdvance = false
        screen(DeviceType.Tv) {
            CompositionLocalProvider(LocalModalOpen provides stack) {
                if (lower) {
                    val f = remember { FocusRequester() }
                    TelvyDialog("Lower", f, onDismissRequest = { lowerDismissals++ }) {
                        TelvyButton(onClick = {}, modifier = Modifier.focusRequester(f)) { TelvyText("L") }
                    }
                }
                if (upper) {
                    val f = remember { FocusRequester() }
                    TelvyDialog("Upper", f, onDismissRequest = { upperDismissals++ }, inputGuard = 1.seconds) {
                        TelvyButton(onClick = {}, modifier = Modifier.focusRequester(f)) { TelvyText("U") }
                    }
                }
            }
        }
        assertFalse(runOnIdle { stack.handleBack() }, "nothing shown: not consumed")
        lower = true
        mainClock.advanceTimeByFrame()
        upper = true
        mainClock.advanceTimeByFrame()
        waitForIdle()
        mainClock.advanceTimeBy(500)
        assertTrue(runOnIdle { stack.handleBack() }, "consumed within the guard")
        assertEquals(0, upperDismissals, "Back at +0.5 s does nothing")
        mainClock.advanceTimeBy(600)
        waitForIdle()
        assertTrue(runOnIdle { stack.handleBack() })
        assertEquals(1, upperDismissals, "Back at +1.1 s dismisses the top layer once")
        assertEquals(0, lowerDismissals, "the lower layer never sees it")
        upper = false
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(runOnIdle { stack.handleBack() })
        assertEquals(1, lowerDismissals, "the lower layer acts once it is the top")
    }
}
