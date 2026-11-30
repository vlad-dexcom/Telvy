package tv.telvy.feature.home

import kotlinx.coroutines.CompletableDeferred
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.SearchFilter
import tv.telvy.data.youtube.api.SearchResult
import tv.telvy.data.youtube.api.TrendingCategory
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import kotlin.time.Duration.Companion.minutes

internal fun video(n: Int, prefix: String = "v"): Video = Video(
    id = VideoId(prefix + n.toString().padStart(11 - prefix.length, '0')),
    title = "Video $prefix$n",
    channel = ChannelRef(ChannelId("UC" + "c".repeat(22)), "Channel"),
    duration = 4.minutes,
    viewCount = 10,
    publishedAt = null,
    thumbnails = emptyList(),
    isLive = false,
)

internal fun page(range: IntRange, prefix: String = "v", next: String? = null): AppResult<Page<Video>> =
    AppResult.Success(Page(range.map { video(it, prefix) }, next?.let(::PageToken)))

private val searchChannel = Channel(ChannelId("UC" + "s".repeat(22)), "C", avatar = emptyList(), subscriberCount = null)

/** Search results: videos [range] with a channel mixed in (the fallback keeps only videos, AC-14b). */
internal fun searchPage(range: IntRange, prefix: String, next: String? = null): AppResult<SearchResult> =
    AppResult.Success(
        SearchResult(
            items = listOf(ContentItem.ChannelItem(searchChannel, description = null, videoCount = null)) +
                range.map { ContentItem.VideoItem(video(it, prefix)) },
            next = next?.let(::PageToken),
            suggestion = null,
            isCorrected = false,
        ),
    )

/**
 * [FakeYouTubeSource] has one trending result for all categories; this one answers per category and per page
 * (`first`/`more`), records `Category:first|more` calls, and can hold a category's calls on [gates]. Search
 * answers per query the same way (`searchFirst`/`searchMore`, unknown queries: no results) and records
 * `query:filter:first|more` in [searchCalls].
 */
internal class TrendingSource(private val fake: FakeYouTubeSource = FakeYouTubeSource()) : YouTubeSource by fake {
    val first = mutableMapOf<TrendingCategory, AppResult<Page<Video>>>()
    val more = mutableMapOf<TrendingCategory, AppResult<Page<Video>>>()
    val trendingCalls = mutableListOf<String>()
    val gates = mutableMapOf<TrendingCategory, CompletableDeferred<Unit>>()
    val searchFirst = mutableMapOf<String, AppResult<SearchResult>>()
    val searchMore = mutableMapOf<String, AppResult<SearchResult>>()
    val searchCalls = mutableListOf<String>()

    override suspend fun search(query: String, filter: SearchFilter, page: PageToken?): AppResult<SearchResult> {
        searchCalls += "$query:$filter:${if (page == null) "first" else "more"}"
        val results = if (page == null) searchFirst else searchMore
        return results[query] ?: AppResult.Success(SearchResult(emptyList(), null, null, false))
    }

    override suspend fun trending(category: TrendingCategory, page: PageToken?): AppResult<Page<Video>> {
        trendingCalls += "$category:${if (page == null) "first" else "more"}"
        gates[category]?.await()
        val results = if (page == null) first else more
        return results[category] ?: AppResult.Success(Page(emptyList(), null))
    }
}
