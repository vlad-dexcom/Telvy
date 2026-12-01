package tv.telvy.core.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

/**
 * Screen-level Back steps that run before the NavHost pops (screens-restyle §3.1 "Platform Back"): the player closing
 * its menu or hiding its overlay, the voice panel cancelling, the Settings pane returning to its section list. Each
 * screen keeps its Back/`Esc` key handler (Desktop, Android before 16) and registers the same action here with
 * [ScreenBackHandler], because on Android 16+ with targetSdk ≥ 36 Back arrives only through the platform dispatcher.
 * The app's platform back handler asks [ModalStack.handleBack] first (modals, the pairing prompt above all, keep
 * priority), then [handleBack].
 */
@Stable
public class ScreenBackHandlers {
    private val handlers = mutableStateListOf<ScreenBackEntry>()

    /** True while some registered handler is enabled on a started screen: a platform Back would go to it. */
    public val isActive: Boolean get() = handlers.any { it.active }

    /** Runs the last registered active handler; false (not consumed) when none is active. */
    public fun handleBack(): Boolean {
        val handler = handlers.lastOrNull { it.active } ?: return false
        handler.onBack()
        return true
    }

    internal fun add(entry: ScreenBackEntry) {
        handlers += entry
    }

    internal fun remove(entry: ScreenBackEntry) {
        handlers -= entry
    }

    public companion object {
        /** The default of [LocalScreenBack] when nothing provides one (previews, isolated tests). */
        public val Default: ScreenBackHandlers = ScreenBackHandlers()
    }
}

internal class ScreenBackEntry {
    var enabled by mutableStateOf(false)
    var started by mutableStateOf(false)
    var onBack: () -> Unit = {}
    val active: Boolean get() = enabled && started
}

/** The app's [ScreenBackHandlers]; [ScreenBackHandlers.Default] when nothing provides one. */
public val LocalScreenBack: ProvidableCompositionLocal<ScreenBackHandlers> =
    staticCompositionLocalOf { ScreenBackHandlers.Default }

/**
 * Registers [onBack] as a screen Back step while [enabled] and while the hosting lifecycle (the NavHost entry) is at
 * least STARTED, so a covered screen (its entry is CREATED) never takes a platform Back (STARTED, as for the player's
 * remote target, remote-control §3.7). Not a replacement for the screen's
 * key handler: it covers only the Back that never arrives as a key event.
 */
@Composable
public fun ScreenBackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    val handlers = LocalScreenBack.current
    val entry = remember { ScreenBackEntry() }
    // Read in composition (not only in the SideEffect), so a lifecycle change recomposes and updates the entry.
    val started = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.STARTED)
    SideEffect {
        entry.enabled = enabled
        entry.started = started
        entry.onBack = onBack
    }
    DisposableEffect(handlers, entry) {
        handlers.add(entry)
        onDispose { handlers.remove(entry) }
    }
}
