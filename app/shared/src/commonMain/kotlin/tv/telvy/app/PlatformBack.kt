package tv.telvy.app

import androidx.compose.runtime.Composable
import tv.telvy.core.ui.component.ModalStack
import tv.telvy.core.ui.component.ScreenBackHandlers

/**
 * screens-restyle §3.1 (platform Back): a Back that the platform delivers outside key events goes first to
 * [ModalStack.handleBack] while a dialog, sheet or the pairing prompt is shown, else to the screen's own Back step
 * ([ScreenBackHandlers.handleBack]: player menu/overlay, voice panel, Settings pane, license text); only when neither
 * takes it does the NavHost pop. Composed after the NavHost so its handler has priority. Android 16+ with targetSdk
 * 36+ sends the TV remote's Back only to `OnBackPressedDispatcher`; phones in touch mode do the same because nothing
 * holds focus. Desktop has no such path (`Esc`/`Back` are key events the same rules handle).
 */
@Composable
internal expect fun PlatformBackHandler(modals: ModalStack, screens: ScreenBackHandlers)
