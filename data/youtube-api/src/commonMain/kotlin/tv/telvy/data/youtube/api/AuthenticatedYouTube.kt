package tv.telvy.data.youtube.api

import tv.telvy.core.common.AppResult
import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import kotlin.jvm.JvmInline
import kotlin.time.Duration

/**
 * YouTube data and actions of the active signed-in account (innertube spec §3.2). Every call snapshots
 * AuthRepository.activeAccount at its start and runs entirely as that account.
 * All methods are main-safe and never throw, except CancellationException.
 * Without an active account they return Failure(AppError.AuthRequired(NotSignedIn)) and send no request.
 *
 * Page tokens are opaque, never persisted, valid only for the producing instance, and bound to the account and the
 * method that produced them.
 */
@Suppress("TooManyFunctions")
public interface AuthenticatedYouTube {
    // Feeds
    public suspend fun subscriptionsFeed(page: PageToken? = null): AppResult<Page<FeedEntry>>

    /** The sections of `homeFeed(ForYou)` / `homeFeedPage(page)` without chips; kept for API stability. */
    public suspend fun recommendations(page: PageToken? = null): AppResult<Page<FeedSection>>

    /** First page of the account's home ([HomeTopic.ForYou]) or a topic feed (home-personalized §3.1). */
    public suspend fun homeFeed(topic: HomeTopic = HomeTopic.ForYou): AppResult<HomeFeed>

    /** Next vertical page ([HomeFeed.next]) or the first page of a chip ([FeedChip.page]). */
    public suspend fun homeFeedPage(page: PageToken): AppResult<HomeFeed>

    /** Continuation of one recommendation shelf ([FeedSection.next]). */
    public suspend fun sectionItems(page: PageToken): AppResult<Page<FeedEntry>>

    public suspend fun history(page: PageToken? = null): AppResult<Page<FeedEntry>>

    public suspend fun subscribedChannels(page: PageToken? = null): AppResult<Page<Channel>>

    // Playlists ("WL" = Watch Later, "LL" = Liked videos; both are valid PlaylistIds)
    public suspend fun myPlaylists(page: PageToken? = null): AppResult<Page<Playlist>>

    /** Contents as seen by the account, so private/unlisted playlists and WL/LL work. */
    public suspend fun playlistEntries(id: PlaylistId, page: PageToken? = null): AppResult<Page<FeedEntry>>

    /** Playlists the user can add [video] to, each with whether it already contains it ("Save to…" dialog). */
    public suspend fun saveTargets(video: VideoId): AppResult<List<PlaylistMembership>>

    /** For "LL" (Liked videos) this likes [video]: YouTube only changes that list through ratings. */
    public suspend fun addToPlaylist(playlist: PlaylistId, video: VideoId): AppResult<Unit>

    /** For "LL" (Liked videos) this removes the like of [video] (same as `setRating(video, Rating.None)`). */
    public suspend fun removeFromPlaylist(playlist: PlaylistId, video: VideoId): AppResult<Unit>

    // Per-video account state and actions
    public suspend fun videoState(video: VideoId): AppResult<VideoAccountState>

    public suspend fun setRating(video: VideoId, rating: Rating): AppResult<Unit>

    public suspend fun subscribe(channel: ChannelId): AppResult<Unit>

    public suspend fun unsubscribe(channel: ChannelId): AppResult<Unit>

    // Watch history / progress

    /**
     * Starts reporting playback of [video] to the account's watch history. Fails with no further requests when
     * the account has no playback-tracking URLs for the video. The session is bound to the account snapshotted here.
     */
    public suspend fun startWatchSession(video: VideoId): AppResult<WatchSession>

    /**
     * Removes [video] from the active account's YouTube watch history, using the [removal] that `history()` returned
     * with it (continue-watching §3.2). Success only when YouTube confirms it. Never retried automatically.
     */
    public suspend fun removeFromHistory(video: VideoId, removal: HistoryRemoval): AppResult<Unit>

    // Age-gated playback

    /**
     * Resolves an age-gated [video] for the active account through the TV `player` response (signed-in-streams §3.2).
     * Failure(AuthRequired(NotSignedIn)) for a guest, before any request.
     */
    public suspend fun ageGatedPlayback(video: VideoId, deobfuscator: StreamDeobfuscator): AppResult<AgeGatedPlayback>
}

/**
 * Opaque permission to remove one item from the account's YouTube watch history. Produced only by
 * AuthenticatedYouTube.history(); bound to the account and the video it came with (another account → AuthRequired,
 * another video → Parsing, both before any request); kept in memory only and never persisted, so it does not outlive
 * the process. toString() never prints the value.
 */
@JvmInline
public value class HistoryRemoval(public val value: String) {
    override fun toString(): String = "HistoryRemoval(***)"
}

public interface WatchSession {
    public val video: VideoId

    /**
     * Player position update; may be called as often as the player likes (for example every second).
     * Requests are throttled internally.
     */
    public suspend fun onProgress(position: Duration, isPlaying: Boolean): AppResult<Unit>

    /** Called after a seek; closes the current watched segment and starts a new one at [to]. */
    public suspend fun onSeek(from: Duration, to: Duration): AppResult<Unit>

    /** Sends the final report; later calls are no-ops returning Success. Idempotent. */
    public suspend fun finish(position: Duration): AppResult<Unit>
}

/** Fraction is clamped to 0f..1f; [position] is present only when YouTube reports seconds, not just a percentage. */
public data class WatchProgress(val fraction: Float, val position: Duration? = null)

/**
 * One item of an account feed with its account-specific state. [removal] is non-null only for entries of `history()`
 * whose item carries a remove-from-history action.
 */
public data class FeedEntry(
    val item: ContentItem,
    val progress: WatchProgress? = null,
    val removal: HistoryRemoval? = null,
)

/** A recommendation shelf. [title] is null for an untitled top shelf; [next] continues the shelf horizontally. */
public data class FeedSection(val title: String?, val items: List<FeedEntry>, val next: PageToken?)

/** Fixed topic feeds of the TV app's categories. ForYou is the account's home. */
public enum class HomeTopic { ForYou, Music, Gaming, News, Sports }

/** A category chip returned by YouTube with the home feed (optional, A/B dependent). [page] selects it. */
public data class FeedChip(val title: String, val page: PageToken)

/**
 * One page of a home/topic feed. [chips] are only present on the first page of HomeTopic.ForYou (empty otherwise).
 * [sections] keep the server order; [next] continues the feed vertically.
 */
public data class HomeFeed(val chips: List<FeedChip>, val sections: List<FeedSection>, val next: PageToken?)

public data class PlaylistMembership(val playlist: Playlist, val containsVideo: Boolean)

public enum class Rating { Like, Dislike, None }

public data class VideoAccountState(
    val video: VideoId,
    val rating: Rating,
    /** Null when the response does not include the channel (e.g. a deleted channel). */
    val channel: ChannelId?,
    val isSubscribed: Boolean?,
    val isInWatchLater: Boolean?,
    val progress: WatchProgress?,
)
