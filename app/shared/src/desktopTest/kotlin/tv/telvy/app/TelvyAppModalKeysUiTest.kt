package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.navigateToTopLevel
import tv.telvy.core.ui.component.TelvyDialog
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * screens-restyle AC-3a (defence in depth, §6.2): `TelvyApp` provides `LocalModalOpen`, and its root key handlers
 * (`EscapeToBack`, `SearchKeysToVoice`) do nothing while a dialog is shown — even for keys that reach them because
 * the dialog does not hold focus.
 */
@OptIn(ExperimentalTestApi::class)
class TelvyAppModalKeysUiTest : TelvyAppUiTest() {
    @Test
    fun ac3aRootKeyHandlersIgnoreKeysWhileAModalIsOpen() = runComposeUiTest {
        start()
        var dialog by mutableStateOf(false)
        // Never attached: the dialog cannot take focus, so keys still bubble through the app's root handlers.
        val detached = FocusRequester()
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(1920.dp, 1080.dp)) {
                TelvyAppContent(
                    Modifier,
                    DeviceType.Tv,
                    nav,
                    overlay = { if (dialog) TelvyDialog("Modal", detached, onDismissRequest = {}) {} },
                ) { appDestinations(nav) }
            }
        }
        waitForIdle()
        runOnIdle { nav.navigateToTopLevel(TopLevelDestination.Library) }
        waitForIdle()
        dialog = true
        waitForIdle()

        press(Key.Back)
        press(Key.Search)
        assertEquals(TopLevelDestination.Library, currentDestination(), "no pop and no voice search while shown")

        dialog = false
        waitForIdle()
        press(Key.Back)
        assertEquals(TopLevelDestination.Home, currentDestination(), "Back acts again after the dialog closed")
        press(Key.Search)
        waitUntil { currentDestination() == TopLevelDestination.Search }
    }
}
