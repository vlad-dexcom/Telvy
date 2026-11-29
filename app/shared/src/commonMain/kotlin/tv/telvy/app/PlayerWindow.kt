package tv.telvy.app

import androidx.compose.runtime.Composable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import tv.telvy.core.common.Log
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.feature.player.UnavailablePlayerEngine
import kotlin.concurrent.Volatile
import kotlin.coroutines.CoroutineContext

/**
 * Window state that follows the visible player (features-public §7 decision 12, §3.10): Android TV allows PiP
 * auto-enter only while a `PlayerRoute` is the visible destination, phones hide the system bars while it is, and
 * Desktop leaves window fullscreen once it is not. [playerVisible] stays true while one player replaces another.
 */
@Composable
internal expect fun PlayerWindowEffect(playerVisible: Boolean, deviceType: DeviceType)

/**
 * Resolves the [PlayerEngine] for the player route. With a [background] context (Desktop: `MpvRuntime.load()`
 * hashes and loads libmpv) the engine is created there, so composition never blocks on it and the route shows a
 * loading state until [engine] is set. Without one it is created synchronously on the first [start].
 */
public class PlayerEngineLoader(
    private val background: CoroutineContext? = null,
    private val create: () -> PlayerEngine,
) {
    private val state = MutableStateFlow<PlayerEngine?>(null)

    @Volatile
    private var started = false

    /** The engine, or null while it is still being created in the background. */
    public val engine: StateFlow<PlayerEngine?> = state.asStateFlow()

    /** Starts creating the engine once (Desktop calls this at startup to warm libmpv up); returns [engine]. */
    public fun start(): StateFlow<PlayerEngine?> {
        if (started) return engine
        started = true
        if (background == null) {
            state.value = create()
        } else {
            CoroutineScope(SupervisorJob() + background).launch {
                state.value = try {
                    create()
                } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                    Log.w(TAG) { "Player engine failed to load: ${e::class.simpleName}" }
                    UnavailablePlayerEngine
                }
            }
        }
        return engine
    }

    private companion object {
        const val TAG = "PlayerEngineLoader"
    }
}
