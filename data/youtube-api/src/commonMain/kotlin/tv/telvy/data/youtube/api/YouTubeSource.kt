package tv.telvy.data.youtube.api

import tv.telvy.core.common.AppResult
import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.StreamInfo
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import kotlin.jvm.JvmInline
import kotlin.time.Duration

/** Unauthenticated public YouTube data. All methods are main-safe and never throw except CancellationException. */
public interface YouTubeSource {
    public suspend fun search(
        query: String,
        filter: SearchFilter = SearchFilter.All,
        page: PageToken? = null,
    ): AppResult<SearchResult>

    public suspend fun searchSuggestions(query: String): AppResult<List<String>>

    public suspend fun videoDetails(id: VideoId): AppResult<VideoDetails>

    /**
     * [refresh] = true bypasses the cache (used after PlayerError.SourceExpired); if the previous result for [id]
     * carried a `pot`, the source first calls PoTokenProvider.invalidate().
     */
    public suspend fun streams(id: VideoId, refresh: Boolean = false): AppResult<StreamInfo>

    public suspend fun related(id: VideoId): AppResult<List<ContentItem>>

    public suspend fun channel(id: ChannelId): AppResult<ChannelDetails>

    public suspend fun channelTab(id: ChannelId, tab: ChannelTab, page: PageToken? = null): AppResult<Page<ContentItem>>

    public suspend fun playlist(id: PlaylistId): AppResult<PlaylistPage>

    public suspend fun playlistItems(id: PlaylistId, page: PageToken): AppResult<Page<Video>>

    public suspend fun trending(category: TrendingCategory, page: PageToken? = null): AppResult<Page<Video>>
}

/** Opaque continuation. Valid only for the source instance/app version that produced it; never persist it. */
@JvmInline
public value class PageToken(public val value: String) {
    /** Continuations embed request URLs and bodies; they are never printed. */
    override fun toString(): String = "PageToken([REDACTED])"
}

public data class Page<out T>(val items: List<T>, val next: PageToken?)

public enum class SearchFilter { All, Videos, Channels, Playlists }

public data class SearchResult(
    val items: List<ContentItem>,
    val next: PageToken?,
    /** "Did you mean" / "Showing results for" text, if YouTube offered one. */
    val suggestion: String?,
    val isCorrected: Boolean,
)

public sealed interface ContentItem {
    public data class VideoItem(val video: Video) : ContentItem

    public data class ChannelItem(val channel: Channel, val description: String?, val videoCount: Long?) : ContentItem

    public data class PlaylistItem(val playlist: Playlist) : ContentItem
}

public data class VideoDetails(
    val video: Video,
    /** Plain text: HTML from YouTube is converted to text; link targets are kept as visible URL text. */
    val description: String,
    val likeCount: Long?,
    /** Avatar + subscriber count when available. */
    val channel: Channel?,
    val tags: List<String>,
    val category: String?,
    val chapters: List<Chapter>,
    val isUpcoming: Boolean,
)

public data class Chapter(val start: Duration, val title: String)

public enum class ChannelTab { Videos, Shorts, Live, Playlists }

public data class ChannelDetails(
    val channel: Channel,
    /** "@name". */
    val handle: String?,
    val description: String,
    val banners: List<Thumbnail>,
    val isVerified: Boolean,
    /** Only tabs present on the channel and in [ChannelTab]. */
    val tabs: List<ChannelTab>,
)

public data class PlaylistPage(val playlist: Playlist, val description: String?, val items: Page<Video>)

/** YouTube removed the general Trending page (July 2025); these are the remaining public charts/kiosks. */
public enum class TrendingCategory { Live, Music, Gaming, MoviesAndTrailers, Podcasts }
