package tv.telvy.data.remote.api

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import kotlin.time.Duration

/** Validated, approved, rate-limited commands only (§3.3, §3.4). */
public sealed interface RemoteCommand {
    /** `setPlaylist` / `setVideo`: start [queue] at its current index from [start]. */
    public data class PlayQueue(val queue: RemoteQueue, val start: Duration) : RemoteCommand

    /** `updatePlaylist`: replace the queue, keep the current video playing. */
    public data class UpdateQueue(val queue: RemoteQueue) : RemoteCommand

    public data object Play : RemoteCommand

    public data object Pause : RemoteCommand

    public data class SeekTo(val position: Duration) : RemoteCommand

    /** [volume] 0..100; [muted] null when the remote did not send it. */
    public data class SetVolume(val volume: Int, val muted: Boolean?) : RemoteCommand

    public data object Next : RemoteCommand

    public data object Previous : RemoteCommand

    public data object Stop : RemoteCommand
}

/** Immutable, validated queue; construct only through [of]. */
public class RemoteQueue private constructor(
    public val videoIds: List<VideoId>,
    public val currentIndex: Int,
    public val playlistId: PlaylistId?,
) {
    public val current: VideoId get() = videoIds[currentIndex]

    public fun next(): VideoId? = videoIds.getOrNull(currentIndex + 1)

    public fun previous(): VideoId? = videoIds.getOrNull(currentIndex - 1)

    /** The same queue positioned at [videoId], or null if it is not in the queue. */
    public fun moveTo(videoId: VideoId): RemoteQueue? {
        val index = videoIds.indexOf(videoId)
        return if (index < 0) null else RemoteQueue(videoIds, index, playlistId)
    }

    override fun equals(other: Any?): Boolean = other is RemoteQueue && other.videoIds == videoIds &&
        other.currentIndex == currentIndex && other.playlistId == playlistId

    override fun hashCode(): Int = (videoIds.hashCode() * 31 + currentIndex) * 31 + playlistId.hashCode()

    override fun toString(): String = "RemoteQueue(size=${videoIds.size}, currentIndex=$currentIndex)"

    public companion object {
        public const val MAX_SIZE: Int = 200

        /** Null if empty, larger than [MAX_SIZE], any ID invalid, or [currentIndex] out of range (§3.3 V2–V4). */
        public fun of(videoIds: List<VideoId>, currentIndex: Int, playlistId: PlaylistId?): RemoteQueue? = when {
            videoIds.isEmpty() || videoIds.size > MAX_SIZE -> null
            currentIndex !in videoIds.indices -> null
            videoIds.any { VideoId.parseOrNull(it.value) == null } -> null
            else -> RemoteQueue(videoIds.toList(), currentIndex, playlistId)
        }
    }
}

public interface RemotePlaybackHub {
    /** Commands for the app coordinator (§3.7). Hot, no replay, buffer 16, DROP_OLDEST. */
    public val commands: SharedFlow<RemoteCommand>

    /** The current remote queue, or null when no remote session started playback. */
    public val queue: StateFlow<RemoteQueue?>

    /** Called by the coordinator after it navigated for Next/Previous/end-of-video. */
    public fun moveTo(videoId: VideoId)

    /** The player on screen registers itself; the last registration wins; [Registration.close] unregisters. */
    public fun register(target: RemotePlaybackTarget): Registration

    public fun interface Registration : AutoCloseable
}

/** Implemented by an adapter around the route's PlayerViewModel (§3.7). Main thread only. */
public interface RemotePlaybackTarget {
    public val status: StateFlow<RemotePlaybackStatus>

    public fun play()

    public fun pause()

    public fun seekTo(position: Duration)

    /** 0f..1f, player volume. */
    public fun setVolume(volume: Float)

    public fun stop()
}

public data class RemotePlaybackStatus(
    val videoId: VideoId?,
    val state: RemotePlayState,
    val position: Duration,
    val duration: Duration?,
    val buffered: Duration,
    /** 0..100. */
    val volume: Int,
    val muted: Boolean,
)

public enum class RemotePlayState { Unstarted, Playing, Paused, Buffering, Ended, Idle }

/** Foreground signal bound by :app:shared (§3.5). */
public interface AppVisibility {
    public val isForeground: StateFlow<Boolean>
}
