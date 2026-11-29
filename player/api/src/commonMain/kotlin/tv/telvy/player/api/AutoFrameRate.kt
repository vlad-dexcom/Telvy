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
    private var closed = false

    private val job: Job = scope.launch {
        player.state.collect { state -> onState(state) }
    }

    public fun close() {
        if (closed) return
        closed = true
        job.cancel()
        if (switched) {
            switched = false
            scope.launch { display.restore() }
        }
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
            // The item may have been stopped/released/replaced meanwhile; resume only the paused item.
            if (player.state.value.videoId == videoId && player.state.value.status != PlaybackStatus.Idle) player.play()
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
