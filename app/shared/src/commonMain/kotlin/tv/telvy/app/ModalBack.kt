package tv.telvy.app

import androidx.compose.runtime.Composable
import tv.telvy.core.ui.component.ModalStack

/**
 * screens-restyle §3.1 (platform Back): while [modals] shows a dialog or sheet, a Back that the platform delivers
 * outside key events goes to [ModalStack.handleBack] and is consumed, so the NavHost below never pops. Composed after
 * the NavHost so its handler has priority. Android 16+ with targetSdk 36+ sends the TV remote's Back only to
 * `OnBackPressedDispatcher`; phones in touch mode do the same because the dialog holds no focus. Desktop has no such
 * path (`Esc` is a key event the dialog handles).
 */
@Composable
internal expect fun ModalBackHandler(modals: ModalStack)
