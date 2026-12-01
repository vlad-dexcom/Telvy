package tv.telvy.app

import androidx.compose.runtime.Composable
import tv.telvy.core.ui.component.ModalStack
import tv.telvy.core.ui.component.ScreenBackHandlers

/** Desktop has no platform back dispatcher: `Esc`/`Back` arrive as key events, handled by the modal and screen keys. */
@Composable
internal actual fun PlatformBackHandler(
    modals: ModalStack,
    screens: ScreenBackHandlers,
    backPress: BackPressTracker,
): Unit = Unit
