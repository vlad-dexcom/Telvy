package tv.telvy.feature.home

import kotlinx.coroutines.CompletableDeferred
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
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

/**
 * [FakeYouTubeSource] has one trending result for all categories; this one answers per category and per page
 * (`first`/`more`), records `Category:first|more` calls, and can hold a category's calls on [gates].
 */
internal class TrendingSource(private val fake: FakeYouTubeSource = FakeYouTubeSource()) : YouTubeSource by fake {
    val first = mutableMapOf<TrendingCategory, AppResult<Page<Video>>>()
    val more = mutableMapOf<TrendingCategory, AppResult<Page<Video>>>()
    val trendingCalls = mutableListOf<String>()
    val gates = mutableMapOf<TrendingCategory, CompletableDeferred<Unit>>()

    override suspend fun trending(category: TrendingCategory, page: PageToken?): AppResult<Page<Video>> {
        trendingCalls += "$category:${if (page == null) "first" else "more"}"
        gates[category]?.await()
        val results = if (page == null) first else more
        return results[category] ?: AppResult.Success(Page(emptyList(), null))
    }
}
