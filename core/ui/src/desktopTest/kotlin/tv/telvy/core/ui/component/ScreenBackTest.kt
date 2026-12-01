package tv.telvy.core.ui.component

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * screens-restyle §3.1 "Screen Back steps": `ScreenBackHandlers.handleBack` runs the last registered enabled step,
 * skips disabled ones, and reports not consumed when none is enabled (the NavHost pops then).
 */
@OptIn(ExperimentalTestApi::class)
class ScreenBackTest {
    @Test
    fun lastEnabledStepTakesBackAndDisabledStepsAreSkipped() = runComposeUiTest {
        val handlers = ScreenBackHandlers()
        var outerEnabled by mutableStateOf(true)
        var innerEnabled by mutableStateOf(true)
        val calls = mutableListOf<String>()
        setContent {
            CompositionLocalProvider(LocalScreenBack provides handlers) {
                ScreenBackHandler(enabled = outerEnabled) { calls += "outer" }
                ScreenBackHandler(enabled = innerEnabled) { calls += "inner" }
            }
        }
        waitForIdle()
        assertTrue(runOnIdle { handlers.isActive })
        assertTrue(runOnIdle { handlers.handleBack() })
        assertEquals(listOf("inner"), calls, "the last registered step wins")
        innerEnabled = false
        waitForIdle()
        assertTrue(runOnIdle { handlers.handleBack() })
        assertEquals(listOf("inner", "outer"), calls, "a disabled step is skipped")
        outerEnabled = false
        waitForIdle()
        assertFalse(runOnIdle { handlers.isActive })
        assertFalse(runOnIdle { handlers.handleBack() }, "nothing enabled: not consumed")
        assertEquals(2, calls.size)
    }
}
