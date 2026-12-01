package tv.telvy.app

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import tv.telvy.core.ui.component.ModalStack
import tv.telvy.core.ui.component.ScreenBackHandlers

/**
 * Registered only while a modal is shown or a screen Back step is active, so its `OnBackPressedDispatcher` callback is
 * always added after (above) the NavHost's and wins over the NavHost pop. Modals always come first.
 */
@Composable
internal actual fun PlatformBackHandler(modals: ModalStack, screens: ScreenBackHandlers, backPress: BackPressTracker) {
    if (modals.isOpen || screens.isActive) {
        BackHandler {
            backPress.onPlatformBack()
            modals.handleBack() || screens.handleBack()
        }
    }
}
