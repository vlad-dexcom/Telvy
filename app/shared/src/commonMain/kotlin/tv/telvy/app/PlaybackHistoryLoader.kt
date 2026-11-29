package tv.telvy.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import tv.telvy.core.common.Log
import tv.telvy.data.youtube.api.PlaybackHistory
import kotlin.coroutines.CoroutineContext

/**
 * Resolves the [PlaybackHistory] singleton on [background] (library §3.8): its creation opens the database and starts
 * the account purge, so it never runs on the main thread or at app start. The first Library or player composition
 * starts it; later compositions get the resolved value at once, so returning to the player shows no loading frame.
 * Without a [background] context (UI tests) it resolves synchronously on the first [start]. If creation fails, the
 * history is [PlaybackHistory.None] (no resume, no recording), as [PlayerEngineLoader] falls back to
 * `UnavailablePlayerEngine`.
 */
internal class PlaybackHistoryLoader(
    private val background: CoroutineContext?,
    private val resolve: () -> PlaybackHistory,
) {
    private val state = MutableStateFlow<PlaybackHistory?>(null)

    @Volatile
    private var started = false

    /** Starts resolving once; returns the history, null while it is still being resolved. */
    fun start(): StateFlow<PlaybackHistory?> {
        if (!started) {
            started = true
            if (background == null) {
                state.value = resolveOrNone()
            } else {
                CoroutineScope(SupervisorJob() + background).launch { state.value = resolveOrNone() }
            }
        }
        return state.asStateFlow()
    }

    /** A failing creation (e.g. the database cannot be opened) must not leave the player loading forever. */
    private fun resolveOrNone(): PlaybackHistory = try {
        resolve()
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        Log.w(TAG) { "Playback history unavailable: ${e::class.simpleName}" }
        PlaybackHistory.None
    }

    private companion object {
        const val TAG = "PlaybackHistoryLoader"
    }
}
