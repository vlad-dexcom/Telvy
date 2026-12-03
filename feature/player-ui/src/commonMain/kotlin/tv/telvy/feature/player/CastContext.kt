package tv.telvy.feature.player

import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import kotlin.time.Duration

/**
 * What the player hands to the phone's cast button (remote-sender §3.8): the current video, its playlist context
 * ([playlistVideoIds] are the loaded playlist entries, at most [MAX_VIDEOS], with [currentIndex] pointing at
 * [videoId]; a single video without a playlist) and the playback [position].
 */
public data class CastContext(
    val videoId: VideoId,
    val playlistId: PlaylistId?,
    val playlistVideoIds: List<VideoId>,
    val currentIndex: Int,
    val position: Duration,
) {
    public companion object {
        /** The receiver's `setPlaylist` limit (remote-control V3). */
        public const val MAX_VIDEOS: Int = 200
    }
}
