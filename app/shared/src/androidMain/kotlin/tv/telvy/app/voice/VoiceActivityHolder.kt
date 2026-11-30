package tv.telvy.app.voice

import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred

/**
 * MainActivity-scoped part of voice input (voice-search §3.3, PlayerActivityHolder pattern): the RECORD_AUDIO
 * permission launcher, registered in [attach] (MainActivity.onCreate, before STARTED), and the running recognition
 * sessions, stopped in [onStop] (no listening in the background or in PiP). Public because MainActivity lives in
 * `:app:android`. Main thread only.
 */
public class VoiceActivityHolder {
    private var activity: ComponentActivity? = null
    private var launcher: ActivityResultLauncher<String>? = null
    private var pending: CompletableDeferred<Boolean>? = null
    private val sessions = mutableSetOf<VoiceSession>()

    /** The attached activity: permission rationale and settings are asked through it. */
    internal val currentActivity: ComponentActivity? get() = activity

    public fun attach(activity: ComponentActivity) {
        if (this.activity === activity) return
        this.activity?.let(::detach)
        this.activity = activity
        launcher = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            pending?.complete(granted)
            pending = null
        }
    }

    public fun detach(activity: ComponentActivity) {
        if (this.activity !== activity) return
        launcher?.unregister()
        launcher = null
        // A re-created activity (configuration change) gets the pending result through its own launcher.
        if (!activity.isChangingConfigurations) {
            pending?.complete(false)
            pending = null
        }
        this.activity = null
    }

    /** From MainActivity.onStop: every running recognition session is stopped. */
    public fun onStop(activity: ComponentActivity) {
        if (this.activity !== activity) return
        sessions.toList().forEach { it.stop() }
    }

    /** Shows the system prompt and returns its pending result; null when no activity is attached. */
    internal fun requestPermission(permission: String): Deferred<Boolean>? {
        val launcher = launcher ?: return null
        pending?.complete(false)
        val result = CompletableDeferred<Boolean>()
        pending = result
        launcher.launch(permission)
        return result
    }

    internal fun register(session: VoiceSession) {
        sessions += session
    }

    internal fun unregister(session: VoiceSession) {
        sessions -= session
    }
}

/** A running recognition session that MainActivity.onStop can stop. */
internal fun interface VoiceSession {
    fun stop()
}
