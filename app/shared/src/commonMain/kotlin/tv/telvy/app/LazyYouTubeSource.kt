package tv.telvy.app

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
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
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException

/**
 * Binds [YouTubeSource] without creating it: resolving it from Koin and composing the first screen do no I/O and
 * touch no NewPipe state (app-shells AC-11). The real source (its HTTP client and NewPipe's process-global
 * initialisation) is created by [create] on the first call, on [io], once. A failed creation is not cached and is
 * returned as `AppError.Unknown` (the [YouTubeSource] contract never throws).
 */
@Suppress("TooManyFunctions") // The YouTubeSource methods.
internal class LazyYouTubeSource(
    private val io: CoroutineDispatcher,
    private val create: () -> YouTubeSource,
) : YouTubeSource {
    private val mutex = Mutex()

    @Volatile
    private var created: YouTubeSource? = null

    /** The created source (creating it on first use); throws if creation fails. */
    suspend fun created(): YouTubeSource = source()

    private suspend fun source(): YouTubeSource =
        created ?: mutex.withLock { created ?: withContext(io) { create() }.also { created = it } }

    private suspend inline fun <T> call(block: (YouTubeSource) -> AppResult<T>): AppResult<T> {
        val source = try {
            source()
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Log.e(Tag, e) { "YouTube source could not be created: ${e::class.simpleName}" }
            return AppResult.Failure(AppError.Unknown("YouTube source could not be created", e))
        }
        return block(source)
    }

    override suspend fun search(query: String, filter: SearchFilter, page: PageToken?): AppResult<SearchResult> =
        call { it.search(query, filter, page) }

    override suspend fun searchSuggestions(query: String): AppResult<List<String>> =
        call { it.searchSuggestions(query) }

    override suspend fun videoDetails(id: VideoId): AppResult<VideoDetails> = call { it.videoDetails(id) }

    override suspend fun streams(id: VideoId, refresh: Boolean): AppResult<StreamInfo> =
        call { it.streams(id, refresh) }

    override suspend fun related(id: VideoId): AppResult<List<ContentItem>> = call { it.related(id) }

    override suspend fun channel(id: ChannelId): AppResult<ChannelDetails> = call { it.channel(id) }

    override suspend fun channelTab(id: ChannelId, tab: ChannelTab, page: PageToken?): AppResult<Page<ContentItem>> =
        call { it.channelTab(id, tab, page) }

    override suspend fun playlist(id: PlaylistId): AppResult<PlaylistPage> = call { it.playlist(id) }

    override suspend fun playlistItems(id: PlaylistId, page: PageToken): AppResult<Page<Video>> =
        call { it.playlistItems(id, page) }

    override suspend fun trending(category: TrendingCategory, page: PageToken?): AppResult<Page<Video>> =
        call { it.trending(category, page) }

    private companion object {
        const val Tag = "YouTube"
    }
}
