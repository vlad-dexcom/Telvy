package tv.telvy.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import tv.telvy.core.ui.component.ModalStack
import tv.telvy.core.ui.component.ScreenBackHandlers

/**
 * screens-restyle §3.1 (platform Back): a Back that the platform delivers outside key events goes first to
 * [ModalStack.handleBack] while a dialog, sheet or the pairing prompt is shown, else to the screen's own Back step
 * ([ScreenBackHandlers.handleBack]: player menu/overlay, voice panel, Settings pane, license text); only when neither
 * takes it does the NavHost pop. Composed after the NavHost so its handler has priority. Android 16+ with targetSdk
 * 36+ sends Back to `OnBackPressedDispatcher`; phones in touch mode do the same because nothing holds focus. Every
 * platform Back is reported to [backPress]. Desktop has no such path (`Esc`/`Back` are key events the same rules
 * handle).
 */
@Composable
internal expect fun PlatformBackHandler(modals: ModalStack, screens: ScreenBackHandlers, backPress: BackPressTracker)

/**
 * One physical Back press, for devices that deliver it twice. An Android 16+ device (API 36 TV emulator, targetSdk 37)
 * still sends the Back key's KeyDown and KeyUp to the focused view and, between them, invokes the platform back
 * callback; acting on both would take two Back steps (e.g. NavHost pop, then `EscapeToBack` pop on the KeyUp). So
 * when the platform acted during a press ([onPlatformBack]: our back handler ran, or the NavHost's popped), the root
 * swallows that press's KeyUp before any key handler sees it. Where the platform does not act during the press
 * (Android before 16, where a consumed key never reaches the dispatcher; Desktop), the key handlers act as before.
 */
internal class BackPressTracker {
    private var held = false
    private var platformActed = false

    /** The platform back callback ran (or the NavHost popped) now. */
    fun onPlatformBack() {
        if (held) platformActed = true
    }

    /** Root `onPreviewKeyEvent`: never consumes a KeyDown; consumes a Back KeyUp the platform already acted on. */
    fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.key != Key.Back) return false
        return when (event.type) {
            KeyEventType.KeyDown -> {
                if (!held) platformActed = false
                held = true
                false
            }
            KeyEventType.KeyUp -> (held && platformActed).also {
                held = false
                platformActed = false
            }
            else -> false
        }
    }
}
