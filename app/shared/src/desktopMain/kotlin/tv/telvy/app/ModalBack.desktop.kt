package tv.telvy.app

import androidx.compose.runtime.Composable
import tv.telvy.core.ui.component.ModalStack

/** Desktop has no platform back dispatcher: `Esc` arrives as a key event and the dialog handles it. */
@Composable
internal actual fun ModalBackHandler(modals: ModalStack): Unit = Unit
