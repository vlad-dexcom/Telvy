package tv.telvy.data.youtube.api

import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.VideoId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** What the player knows about the item it plays; used for the local history row and the account session. */
public data class PlaybackSubject(
    val video: VideoId,
    val title: String,
    val channel: ChannelRef,
    /** null or ≤ 0 = unknown. */
    val duration: Duration?,
    val isLive: Boolean,
) {
    /** Titles and IDs are user data (plan §3.8): never printed. */
    override fun toString(): String = "PlaybackSubject(duration=$duration, isLive=$isLive)"
}

/**
 * Playback history for the active identity (guest or signed-in account), spec library §3.1. Implemented by
 * `:feature:library` (DefaultPlaybackHistory) and bound by `:app:shared`. Methods never throw, except
 * CancellationException.
 */
public interface PlaybackHistory {
    /**
     * Where to resume [video], or null to start at 0. Live items and unknown durations → null. Bounded by
     * [ResumeLookupTimeout]: a slow or failing lookup gives null, never an error.
     */
    public suspend fun resumePosition(video: VideoId, duration: Duration?): Duration?

    /**
     * Starts recording one playback for the identity active now. The returned recording is fire-and-forget: its
     * calls never suspend and are processed in call order on the implementation's own scope, so finish() also
     * completes after the caller's scope (e.g. viewModelScope) is cancelled.
     */
    public fun startRecording(subject: PlaybackSubject): PlaybackRecording

    public companion object {
        public val ResumeLookupTimeout: Duration = 1_500.milliseconds

        /** Resumes nothing and records nothing (default for player-ui tests and previews). */
        public val None: PlaybackHistory = object : PlaybackHistory {
            override suspend fun resumePosition(video: VideoId, duration: Duration?): Duration? = null

            override fun startRecording(subject: PlaybackSubject): PlaybackRecording = PlaybackRecording.None

            override fun toString(): String = "PlaybackHistory.None"
        }
    }
}

public interface PlaybackRecording {
    public fun onProgress(position: Duration, isPlaying: Boolean)

    public fun onSeek(from: Duration, to: Duration)

    /** Final position; later calls of any method are ignored. Idempotent. */
    public fun finish(position: Duration)

    public companion object {
        /** Records nothing. */
        public val None: PlaybackRecording = object : PlaybackRecording {
            override fun onProgress(position: Duration, isPlaying: Boolean) = Unit

            override fun onSeek(from: Duration, to: Duration) = Unit

            override fun finish(position: Duration) = Unit

            override fun toString(): String = "PlaybackRecording.None"
        }
    }
}
