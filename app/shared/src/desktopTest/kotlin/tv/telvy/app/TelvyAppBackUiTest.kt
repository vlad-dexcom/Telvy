package tv.telvy.app

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.SearchRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.navigateToTopLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalTestApi::class)
class TelvyAppBackUiTest : TelvyAppUiTest() {
    /** AC-8: on Desktop the selected item also takes initial focus, so keys (Esc) work before any click. */
    @Test
    fun ac8DesktopKeyboardWorksWithoutPointer() = runComposeUiTest {
        start()
        app(DeviceType.Desktop, 1024.dp, 768.dp)
        item(TopLevelDestination.Home).assertIsFocused()
        // Library, not Search: the Search query field takes focus there and keeps Esc (the last test below).
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        press(Key.Enter)
        assertEquals(TopLevelDestination.Library, currentDestination())
        press(Key.Escape)
        assertEquals(TopLevelDestination.Home, currentDestination())
    }

    /** AC-8: Esc on a non-start destination returns Home; Esc at Home changes nothing. */
    @Test
    fun ac8EscapeGoesBackOnDesktop() = runComposeUiTest {
        start()
        app(DeviceType.Desktop, 1024.dp, 768.dp)
        item(TopLevelDestination.Library).performClick()
        waitForIdle()
        assertEquals(TopLevelDestination.Library, currentDestination())
        press(Key.Escape)
        assertEquals(TopLevelDestination.Home, currentDestination())
        assertNull(runOnIdle { nav.previousBackStackEntry })
        val homeEntry = runOnIdle { nav.currentBackStackEntry }
        press(Key.Escape)
        assertEquals(TopLevelDestination.Home, currentDestination())
        assertEquals(homeEntry, runOnIdle { nav.currentBackStackEntry })
    }

    /** AC-8: Backspace is not a back key. */
    @Test
    fun ac8BackspaceDoesNotNavigate() = runComposeUiTest {
        start()
        app(DeviceType.Desktop, 1024.dp, 768.dp)
        item(TopLevelDestination.Search).performClick()
        press(Key.Backspace)
        assertEquals(TopLevelDestination.Search, currentDestination())
    }

    /** AC-8: Esc while a text field is focused does not navigate. */
    @Test
    fun ac8EscapeInTextFieldDoesNotNavigate() = runComposeUiTest {
        setContent {
            nav = rememberNavController()
            TelvyRoot(deviceType = DeviceType.Desktop) {
                EscapeToBack(nav) {
                    NavHost(nav, startDestination = HomeRoute) {
                        composable<HomeRoute> {}
                        composable<SearchRoute> {
                            var text by remember { mutableStateOf("") }
                            Column {
                                BasicTextField(text, { text = it }, Modifier.testTag("field"))
                                Box(Modifier.size(10.dp).testTag("other").focusable())
                            }
                        }
                    }
                }
            }
        }
        runOnIdle { nav.navigateToTopLevel(TopLevelDestination.Search) }
        onNodeWithTag("field").requestFocus()
        press(Key.Escape)
        assertEquals(TopLevelDestination.Search, currentDestination())
        // Once focus leaves the field, Esc navigates again.
        onNodeWithTag("other").requestFocus()
        press(Key.Escape)
        assertEquals(TopLevelDestination.Home, currentDestination())
    }
}
