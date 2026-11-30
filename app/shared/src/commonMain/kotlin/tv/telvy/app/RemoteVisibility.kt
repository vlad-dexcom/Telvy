package tv.telvy.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.stateIn
import tv.telvy.data.remote.api.AppVisibility
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * remote-control §3.5/§3.9: foreground follows [started] (Android: `ProcessLifecycleOwner` ON_START/ON_STOP), and a stop
 * takes effect only after [stopDelay] (10 s), so configuration changes and PiP transitions do not restart the runtime.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal class DebouncedAppVisibility(
    started: Flow<Boolean>,
    scope: CoroutineScope,
    initial: Boolean,
    stopDelay: Duration = StopDebounce,
) : AppVisibility {
    override val isForeground: StateFlow<Boolean> = started
        .distinctUntilChanged()
        .transformLatest { isStarted ->
            if (!isStarted) delay(stopDelay)
            emit(isStarted)
        }
        .stateIn(scope, SharingStarted.Eagerly, initial)

    companion object {
        val StopDebounce: Duration = 10.seconds
    }
}

/** Desktop (§7 decision 2): remote control runs while the application runs, also minimized. */
internal object AlwaysForeground : AppVisibility {
    override val isForeground: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()
}
