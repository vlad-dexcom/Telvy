package tv.telvy.player.api

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.telvy.core.model.VideoId
import kotlin.time.Duration

/**
 * Observes the player and switches the display mode when the content frame rate becomes known.
 *
 * When [AfrSettings.enabled] and `state.current.frameRate` becomes known for a new `videoId`, the best mode from
 * [FrameRateMatcher] is applied if it differs from the current one (pausing for [AfrSettings.pauseDuringSwitch] if
 * the player is playing). On status Idle (also reached by `release()`) and on [close] the original mode is restored
 * if a switch happened. Settings are read per item. Run [scope] on the main thread.
 */
public class AutoFrameRate(
    private val player: PlayerController,
    private val display: FrameRateController,
    private val settings: StateFlow<AfrSettings>,
    private val scope: CoroutineScope,
) {
    private var handledVideoId: VideoId? = null
    private var switched = false

    // The restore lives in the collector's `finally`, so it also runs when [scope] itself is cancelled (e.g. a
    // ViewModel scope cleared before close()), not only via close().
    private val job: Job = scope.launch {
        try {
            player.state.collect { state -> onState(state) }
        } finally {
            restoreIfSwitched()
        }
    }

    /** Stops observing and restores the original display mode if a switch happened. Idempotent. */
    public fun close() {
        job.cancel()
    }

    @Suppress("ReturnCount") // guard clauses
    private suspend fun onState(state: PlayerState) {
        if (state.status == PlaybackStatus.Idle) {
            handledVideoId = null
            restoreIfSwitched()
            return
        }
        val videoId = state.videoId ?: return
        val frameRate = state.current?.frameRate ?: return
        if (videoId == handledVideoId) return
        handledVideoId = videoId
        val afr = settings.value
        if (!afr.enabled || !display.isSupported) return
        val current = display.currentMode.value
        val mode = FrameRateMatcher.bestMode(frameRate, display.supportedModes.value, current) ?: return
        if (mode == current) return
        if (afr.pauseDuringSwitch > Duration.ZERO && state.isPlaying) {
            player.pause()
            switchTo(mode)
            delay(afr.pauseDuringSwitch)
            // Resume only our own pause: same item, still Ready and still paused (the user did not press play,
            // and the item did not end, fail, stop or get released meanwhile).
            val now = player.state.value
            if (now.videoId == videoId && now.status == PlaybackStatus.Ready && !now.playWhenReady) player.play()
        } else {
            switchTo(mode)
        }
    }

    private suspend fun switchTo(mode: DisplayMode) {
        switched = true
        display.switchTo(mode)
    }

    private suspend fun restoreIfSwitched() {
        if (!switched) return
        switched = false
        withContext(NonCancellable) { display.restore() }
    }
}
