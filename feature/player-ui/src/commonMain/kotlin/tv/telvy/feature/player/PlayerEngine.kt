package tv.telvy.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import tv.telvy.core.model.Segment
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.model.VideoId
import tv.telvy.player.api.AudioPreference
import tv.telvy.player.api.CodecPreference
import tv.telvy.player.api.FrameRateController
import tv.telvy.player.api.NoOpFrameRateController
import tv.telvy.player.api.PlaybackItem
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackProgress
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.PlayerError
import tv.telvy.player.api.PlayerEvent
import tv.telvy.player.api.PlayerState
import tv.telvy.player.api.SeekReason
import tv.telvy.player.api.SegmentAction
import tv.telvy.player.api.SegmentProvider
import tv.telvy.player.api.SubtitleCue
import tv.telvy.player.api.SubtitlePreference
import tv.telvy.player.api.VideoQualityPreference
import tv.telvy.player.api.ui.ScaleMode
import tv.telvy.player.api.ui.VideoSurfaceRenderer
import kotlin.time.Duration

/**
 * Engine hook bound by `:app:*` (features-public §3.7.1, §7 decision 6): Media3 on Android, mpv on Desktop.
 */
public interface PlayerEngine {
    /** New controller per player screen; released by PlayerViewModel.onCleared on the main thread. */
    public fun createController(): PlayerController

    public val surfaceRenderer: VideoSurfaceRenderer

    /** DisplayFrameRateController on Android TV, NoOpFrameRateController elsewhere. */
    public val frameRateController: FrameRateController

    public val defaults: PlaybackDefaults

    /** Non-null only where PiP is enabled (Android TV in MVP, player-media3 §7 decision 6). */
    public val pictureInPicture: PictureInPictureControl? get() = null

    /** Desktop: window fullscreen; phone: immersive system bars; TV: null (always full screen). */
    public val fullscreen: FullscreenControl? get() = null
}

public data class PlaybackDefaults(val allowSoftwareDecoding: Boolean, val preferHdr: Boolean)

public interface PictureInPictureControl {
    public val isSupported: Boolean

    public fun enter(): Boolean
}

public interface FullscreenControl {
    public val isFullscreen: StateFlow<Boolean>

    public fun setFullscreen(value: Boolean)
}

/**
 * Used when no engine is available (engine not merged yet, mpv natives missing): every load →
 * Error(UnsupportedFormat).
 */
public object UnavailablePlayerEngine : PlayerEngine {
    override fun createController(): PlayerController = UnavailablePlayerController()

    override val surfaceRenderer: VideoSurfaceRenderer = object : VideoSurfaceRenderer {
        @Composable
        override fun VideoSurface(controller: PlayerController, modifier: Modifier, scaleMode: ScaleMode) {
            Box(modifier.background(Color.Black))
        }
    }

    override val frameRateController: FrameRateController = NoOpFrameRateController

    override val defaults: PlaybackDefaults = PlaybackDefaults(allowSoftwareDecoding = true, preferHdr = false)
}

/** Segment hook for `third-party`; the default binding is [None] (no provider, no actions). */
public interface SegmentSkipSource {
    public val provider: SegmentProvider
    public val actions: StateFlow<Map<SegmentCategory, SegmentAction>>

    /**
     * Called by PlayerViewModel on SegmentEvent.Skipped and after skipSegment() (third-party §3.6.1, for the opt-in
     * SponsorBlock "viewed" ping). Default no-op.
     */
    public fun onSkipped(videoId: VideoId, segment: Segment) {}

    public companion object {
        public val None: SegmentSkipSource = object : SegmentSkipSource {
            override val provider: SegmentProvider = SegmentProvider.None
            override val actions: StateFlow<Map<SegmentCategory, SegmentAction>> =
                MutableStateFlow(emptyMap<SegmentCategory, SegmentAction>()).asStateFlow()
        }
    }
}

/** Plays nothing: every load ends in Error(UnsupportedFormat); other commands only update the state. */
@Suppress("TooManyFunctions") // the PlayerController command surface
private class UnavailablePlayerController : PlayerController {
    private val stateFlow = MutableStateFlow(PlayerState.Initial)
    private val eventsFlow = MutableSharedFlow<PlayerEvent>()
    private var released = false

    override val state: StateFlow<PlayerState> = stateFlow.asStateFlow()
    override val progress: StateFlow<PlaybackProgress> =
        MutableStateFlow(PlaybackProgress(Duration.ZERO, Duration.ZERO, null)).asStateFlow()
    override val events: SharedFlow<PlayerEvent> = eventsFlow.asSharedFlow()
    override val cues: StateFlow<List<SubtitleCue>> = MutableStateFlow(emptyList<SubtitleCue>()).asStateFlow()

    override fun load(
        item: PlaybackItem,
        preferences: PlaybackPreferences,
        startPosition: Duration,
        playWhenReady: Boolean,
    ) {
        checkAlive()
        stateFlow.value = PlayerState.Initial.copy(
            status = PlaybackStatus.Error,
            videoId = item.videoId,
            isLive = item.isLive,
            preferences = preferences,
            error = PlayerError.UnsupportedFormat("No player engine available"),
        )
    }

    override fun play(): Unit = checkAlive()

    override fun pause(): Unit = checkAlive()

    override fun seekTo(position: Duration, reason: SeekReason): Unit = checkAlive()

    override fun seekBy(offset: Duration): Unit = checkAlive()

    override fun stop() {
        checkAlive()
        stateFlow.value = PlayerState.Initial
    }

    override fun release() {
        released = true
        stateFlow.value = PlayerState.Initial
    }

    override fun setSpeed(speed: Float): Unit = checkAlive()

    override fun setVolume(volume: Float): Unit = checkAlive()

    override fun setVideoQuality(preference: VideoQualityPreference): Unit = checkAlive()

    override fun setCodecPreference(preference: CodecPreference): Unit = checkAlive()

    override fun setAudio(preference: AudioPreference): Unit = checkAlive()

    override fun setSubtitles(preference: SubtitlePreference): Unit = checkAlive()

    private fun checkAlive() {
        check(!released) { "Player is released" }
    }
}
