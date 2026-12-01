package tv.telvy.app

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import tv.telvy.core.ui.component.ModalStack

/**
 * Registered only while a modal is shown, so its `OnBackPressedDispatcher` callback is always added after (above) the
 * NavHost's and wins over the NavHost pop.
 */
@Composable
internal actual fun ModalBackHandler(modals: ModalStack) {
    if (modals.isOpen) BackHandler { modals.handleBack() }
}
