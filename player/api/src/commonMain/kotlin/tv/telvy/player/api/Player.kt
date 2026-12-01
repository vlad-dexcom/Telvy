package tv.telvy.player.api

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import tv.telvy.core.common.Redactor
import tv.telvy.core.model.VideoCodec
import tv.telvy.core.model.VideoId
import kotlin.time.Duration

public enum class PlaybackStatus { Idle, Loading, Buffering, Ready, Ended, Error }

/**
 * Engine failure. [detail] is free text from the engine, sanitized at construction: URLs are replaced by `[URL]`,
 * then [Redactor.redact] masks remaining secrets. Engines must log only [detail].
 */
public sealed interface PlayerError {
    public val detail: String

    /** HTTP 403/410 on a stream URL: the caller re-resolves the streams and reloads at the current position. */
    @ConsistentCopyVisibility
    public data class SourceExpired private constructor(override val detail: String) : PlayerError {
        public companion object {
            public operator fun invoke(detail: String): SourceExpired = SourceExpired(sanitize(detail))
        }
    }

    @ConsistentCopyVisibility
    public data class Network private constructor(override val detail: String) : PlayerError {
        public companion object {
            public operator fun invoke(detail: String): Network = Network(sanitize(detail))
        }
    }

    /** Includes `NoPlayableVideo`/`NoPlayableAudio` selections. */
    @ConsistentCopyVisibility
    public data class UnsupportedFormat private constructor(override val detail: String) : PlayerError {
        public companion object {
            public operator fun invoke(detail: String): UnsupportedFormat = UnsupportedFormat(sanitize(detail))
        }
    }

    @ConsistentCopyVisibility
    public data class Decoder private constructor(override val detail: String) : PlayerError {
        public companion object {
            public operator fun invoke(detail: String): Decoder = Decoder(sanitize(detail))
        }
    }

    @ConsistentCopyVisibility
    public data class Unknown private constructor(override val detail: String) : PlayerError {
        public companion object {
            public operator fun invoke(detail: String): Unknown = Unknown(sanitize(detail))
        }
    }
}

private fun sanitize(detail: String): String = Redactor.redact(maskUrls(detail))

public enum class DecoderKind { Hardware, Software, Unknown }

/** What the engine is actually rendering right now (may differ from the preference under Auto). */
public data class CurrentFormat(
    val codec: VideoCodec?,
    val width: Int,
    val height: Int,
    /** Engine-reported, e.g. 23.976; falls back to the stream fps. */
    val frameRate: Float?,
    val isHdr: Boolean,
    val decoder: DecoderKind,
    val audioTrack: AudioTrackId?,
    val subtitle: SubtitleId?,
)

/** Contains no URLs by construction. */
public data class PlayerState(
    val status: PlaybackStatus,
    val playWhenReady: Boolean,
    val videoId: VideoId?,
    val isLive: Boolean,
    val speed: Float,
    val volume: Float,
    val preferences: PlaybackPreferences?,
    val tracks: AvailableTracks,
    val current: CurrentFormat?,
    val error: PlayerError?,
) {
    val isPlaying: Boolean get() = status == PlaybackStatus.Ready && playWhenReady

    /**
     * Whether the engine keeps the display awake (no screensaver/sleep): playback is intended and not stalled by an
     * end or error, i.e. playing, loading or buffering. Paused, ended, failed and idle players let the device sleep.
     */
    val keepsScreenOn: Boolean
        get() = playWhenReady &&
            status in setOf(PlaybackStatus.Loading, PlaybackStatus.Buffering, PlaybackStatus.Ready)

    public companion object {
        /** Idle, nothing loaded, speed 1, volume 1. */
        public val Initial: PlayerState = PlayerState(
            status = PlaybackStatus.Idle,
            playWhenReady = false,
            videoId = null,
            isLive = false,
            speed = 1f,
            volume = 1f,
            preferences = null,
            tracks = AvailableTracks.Empty,
            current = null,
            error = null,
        )
    }
}

public data class PlaybackProgress(val position: Duration, val bufferedPosition: Duration, val duration: Duration?)

public enum class SeekReason { User, SegmentSkip }

public sealed interface PlayerEvent {
    public data class PositionDiscontinuity(val from: Duration, val to: Duration, val reason: SeekReason) : PlayerEvent

    public data class ItemEnded(val videoId: VideoId) : PlayerEvent
}

/** Subtitle text currently on screen; rendered by player-ui in Compose (engines disable native rendering). */
public data class SubtitleCue(val text: String)

/**
 * Commands are non-blocking and must be called on the main thread. All commands after [release] throw
 * IllegalStateException; [release] itself is idempotent.
 *
 * Ordering: a seek emits [PlayerEvent.PositionDiscontinuity] before [progress] reflects the new position, so
 * observers such as [SegmentSkipper] can tell seeks from playback.
 */
@Suppress("TooManyFunctions") // the command surface is normative (spec §3.4)
public interface PlayerController {
    public val state: StateFlow<PlayerState>

    /** While isPlaying: updated at least every 500 ms; immediately after load/seek/discontinuity. */
    public val progress: StateFlow<PlaybackProgress>

    /** replay = 0. */
    public val events: SharedFlow<PlayerEvent>
    public val cues: StateFlow<List<SubtitleCue>>

    /**
     * Runs [StreamSelector]; a failed selection enters [PlaybackStatus.Error] with [PlayerError.UnsupportedFormat].
     * Applies `preferences.speed`, [startPosition] and [playWhenReady].
     */
    public fun load(
        item: PlaybackItem,
        preferences: PlaybackPreferences,
        startPosition: Duration = Duration.ZERO,
        playWhenReady: Boolean = true,
    )

    public fun play()

    public fun pause()

    /** Clamped to [0, duration]; ignored for live outside the seekable window. */
    public fun seekTo(position: Duration, reason: SeekReason = SeekReason.User)

    public fun seekBy(offset: Duration)

    /** Back to Idle; keeps no item. Display mode restore is handled by AutoFrameRate (status Idle). */
    public fun stop()

    /** Moves the state to Idle with no item (like [stop]) and frees the engine. */
    public fun release()

    /** 0.25..4.0 inclusive, pitch preserved; otherwise IllegalArgumentException. */
    public fun setSpeed(speed: Float)

    /** 0.0..1.0 inclusive; otherwise IllegalArgumentException. */
    public fun setVolume(volume: Float)

    public fun setVideoQuality(preference: VideoQualityPreference)

    public fun setCodecPreference(preference: CodecPreference)

    public fun setAudio(preference: AudioPreference)

    public fun setSubtitles(preference: SubtitlePreference)
}
