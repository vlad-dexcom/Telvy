package tv.telvy.core.navigation

import kotlinx.serialization.Serializable
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

// IDs are carried as String (navigation-compose has no NavType for value classes); the destination validates them
// with the *OrNull accessors below and shows a "not found" error for invalid input (features-public AC-6).

/** Video details (`:feature:video`). */
@Serializable
public data class VideoRoute(val videoId: String)

/** Full-window player (`:feature:player-ui`). */
@Serializable
public data class PlayerRoute(
    val videoId: String,
    /** Playlist context for "next" (features-public PR-D). */
    val playlistId: String? = null,
    /** Chapter / "play from here"; negative values are clamped to 0, the player clamps to the duration. */
    val startPositionMs: Long = 0,
    /** remote-control §3.7: "next" and autoplay follow the phone's queue (`RemotePlaybackHub.queue`). */
    val remoteQueue: Boolean = false,
)

/** Channel (`:feature:channel`). */
@Serializable
public data class ChannelRoute(val channelId: String)

/** Playlist (`:feature:playlist`). */
@Serializable
public data class PlaylistRoute(val playlistId: String)

public fun VideoRoute.videoIdOrNull(): VideoId? = VideoId.parseOrNull(videoId)

public fun PlayerRoute.videoIdOrNull(): VideoId? = VideoId.parseOrNull(videoId)

/** The playlist context, or null when absent or invalid (an invalid context only disables "next"). */
public fun PlayerRoute.playlistIdOrNull(): PlaylistId? = playlistId?.let(PlaylistId::parseOrNull)

/** [PlayerRoute.startPositionMs] clamped to ≥ 0. */
public val PlayerRoute.startPosition: Duration get() = startPositionMs.coerceAtLeast(0).milliseconds

public fun ChannelRoute.channelIdOrNull(): ChannelId? = ChannelId.parseOrNull(channelId)

public fun PlaylistRoute.playlistIdOrNull(): PlaylistId? = PlaylistId.parseOrNull(playlistId)
