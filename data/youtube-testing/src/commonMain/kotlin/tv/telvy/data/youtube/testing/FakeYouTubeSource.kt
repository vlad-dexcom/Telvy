package tv.telvy.data.youtube.testing

import kotlinx.coroutines.CompletableDeferred
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.StreamInfo
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.ChannelDetails
import tv.telvy.data.youtube.api.ChannelTab
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.PlaylistPage
import tv.telvy.data.youtube.api.SearchFilter
import tv.telvy.data.youtube.api.SearchResult
import tv.telvy.data.youtube.api.TrendingCategory
import tv.telvy.data.youtube.api.VideoDetails
import tv.telvy.data.youtube.api.YouTubeSource
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.update

/**
 * Configurable in-memory source for feature tests; records calls as `method(arg, …)` strings. Every result defaults
 * to `Failure(Unavailable(NotFound))` until configured. Page tokens are ignored: each method returns its one result.
 */
@OptIn(ExperimentalAtomicApi::class)
@Suppress("TooManyFunctions")
public class FakeYouTubeSource : YouTubeSource {
    private val recorded = AtomicReference(emptyList<String>())

    public val calls: List<String> get() = recorded.load()

    public var searchResult: AppResult<SearchResult> = notConfigured
    public var searchSuggestionsResult: AppResult<List<String>> = notConfigured
    public var videoDetailsResult: AppResult<VideoDetails> = notConfigured
    public var streamsResult: AppResult<StreamInfo> = notConfigured
    public var relatedResult: AppResult<List<ContentItem>> = notConfigured
    public var channelResult: AppResult<ChannelDetails> = notConfigured
    public var channelTabResult: AppResult<Page<ContentItem>> = notConfigured
    public var playlistResult: AppResult<PlaylistPage> = notConfigured
    public var playlistItemsResult: AppResult<Page<Video>> = notConfigured
    public var trendingResult: AppResult<Page<Video>> = notConfigured

    /** While set, `videoDetails` waits for it after recording the call (video-card-menu tests: busy lookups). */
    public var videoDetailsGate: CompletableDeferred<Unit>? = null

    override suspend fun search(query: String, filter: SearchFilter, page: PageToken?): AppResult<SearchResult> =
        record("search($query, $filter, ${page != null})", searchResult)

    override suspend fun searchSuggestions(query: String): AppResult<List<String>> =
        record("searchSuggestions($query)", searchSuggestionsResult)

    override suspend fun videoDetails(id: VideoId): AppResult<VideoDetails> {
        val result = record("videoDetails($id)", videoDetailsResult)
        videoDetailsGate?.await()
        return result
    }

    override suspend fun streams(id: VideoId, refresh: Boolean): AppResult<StreamInfo> =
        record("streams($id, $refresh)", streamsResult)

    override suspend fun related(id: VideoId): AppResult<List<ContentItem>> = record("related($id)", relatedResult)

    override suspend fun channel(id: ChannelId): AppResult<ChannelDetails> = record("channel($id)", channelResult)

    override suspend fun channelTab(id: ChannelId, tab: ChannelTab, page: PageToken?): AppResult<Page<ContentItem>> =
        record("channelTab($id, $tab, ${page != null})", channelTabResult)

    override suspend fun playlist(id: PlaylistId): AppResult<PlaylistPage> = record("playlist($id)", playlistResult)

    override suspend fun playlistItems(id: PlaylistId, page: PageToken): AppResult<Page<Video>> =
        record("playlistItems($id)", playlistItemsResult)

    override suspend fun trending(category: TrendingCategory, page: PageToken?): AppResult<Page<Video>> =
        record("trending($category, ${page != null})", trendingResult)

    private fun <T> record(call: String, result: AppResult<T>): AppResult<T> {
        recorded.update { it + call }
        return result
    }

    private companion object {
        val notConfigured = AppResult.Failure(AppError.Unavailable(UnavailableReason.NotFound, "Not configured"))
    }
}

/** Minimal [VideoDetails] of [video] (everything but the video empty), for `videoDetailsResult`. */
public fun videoDetailsOf(video: Video): VideoDetails = VideoDetails(
    video = video,
    description = "",
    likeCount = null,
    channel = null,
    tags = emptyList(),
    category = null,
    chapters = emptyList(),
    isUpcoming = false,
)
