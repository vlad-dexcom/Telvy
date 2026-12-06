package tv.telvy.data.youtube.newpipe

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.appResultOf
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Playlist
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
import tv.telvy.data.youtube.api.PoTokenProvider
import tv.telvy.data.youtube.api.SearchFilter
import tv.telvy.data.youtube.api.SearchResult
import tv.telvy.data.youtube.api.StreamDeobfuscator
import tv.telvy.data.youtube.api.TrendingCategory
import tv.telvy.data.youtube.api.VideoDetails
import tv.telvy.data.youtube.api.YouTubeSource
import kotlin.time.Clock

/** [YouTubeSource] on NewPipeExtractor. Created once per process by [NewPipeYouTubeSourceFactory.create]. */
@Suppress("TooManyFunctions", "LongParameterList") // the YouTubeSource methods; constructor injection
public class NewPipeYouTubeSource internal constructor(
    private val gateway: NewPipeGateway,
    private val bridge: PoTokenBridge,
    private val poTokenProvider: PoTokenProvider,
    config: NewPipeConfig,
    private val dispatchers: DispatcherProvider,
    private val clock: Clock,
    /**
     * Telvy's own `n`/sig extractor ([PlayerJsDeobfuscator], signed-in-streams §3.3) on this source's cookie-less
     * downloader and Rhino sandbox. Only the signed-in age-gated path uses it; the anonymous path never prepares a
     * player.
     */
    public val streamDeobfuscator: StreamDeobfuscator,
) : YouTubeSource {
    private val cache = StreamInfoCache(clock, config.cacheTtl, config.cacheSize)

    /** Changes NewPipe Localization/ContentCountry for subsequent requests and clears the cache. */
    public fun updateLocale(languageTag: String, country: String) {
        gateway.setLocale(languageTag, country)
        cache.clear()
    }

    override suspend fun search(query: String, filter: SearchFilter, page: PageToken?): AppResult<SearchResult> =
        call {
            val newPipePage = page?.let(PageTokenCodec::decode)
            val result = gateway.search(query, filter, newPipePage)
            SearchResult(
                items = NewPipeMapper.contentItems(result.items).filter(filter::accepts),
                next = PageTokenCodec.encode(result.next),
                suggestion = result.suggestion?.takeIf { it.isNotBlank() },
                isCorrected = result.isCorrected,
            )
        }

    override suspend fun searchSuggestions(query: String): AppResult<List<String>> =
        call { gateway.suggestions(query).filter { it.isNotBlank() } }

    override suspend fun videoDetails(id: VideoId): AppResult<VideoDetails> =
        call {
            try {
                StreamMapper.videoDetails(extraction(id).info)
            } catch (e: UpcomingVideoException) {
                e.details
            }
        }

    override suspend fun streams(id: VideoId, refresh: Boolean): AppResult<StreamInfo> {
        if (refresh && cache.evict(id)) {
            // The provider must not throw, but a misbehaving one must not break "never throws" either.
            val invalidated = appResultOf(ErrorMapper::map) { poTokenProvider.invalidate() }
            if (invalidated is AppResult.Failure) return invalidated
        }
        return call {
            val extraction = extraction(id)
            extraction.streams ?: throw extraction.streamsError ?: NoPlayableStreamsException()
        }
    }

    override suspend fun related(id: VideoId): AppResult<List<ContentItem>> =
        call { NewPipeMapper.contentItems(extraction(id).info.relatedItems.orEmpty()) }

    override suspend fun channel(id: ChannelId): AppResult<ChannelDetails> = call {
        ChannelMapper.channelDetails(id, gateway.channel(id))
    }

    override suspend fun channelTab(id: ChannelId, tab: ChannelTab, page: PageToken?): AppResult<Page<ContentItem>> =
        call {
            val newPipePage = page?.let(PageTokenCodec::decode)
            val result = gateway.channelTab(id, tab, newPipePage)
            Page(NewPipeMapper.contentItems(result.items), PageTokenCodec.encode(result.next))
        }

    override suspend fun playlist(id: PlaylistId): AppResult<PlaylistPage> = call {
        val info = gateway.playlist(id)
        val ownerId = NewPipeMapper.channelId(info.uploaderUrl)
        PlaylistPage(
            playlist = Playlist(
                id = id,
                title = info.name.orEmpty(),
                owner = ownerId?.let { ChannelRef(it, info.uploaderName.orEmpty()) },
                videoCount = NewPipeMapper.countOrNull(info.streamCount)?.takeIf { it <= Int.MAX_VALUE }?.toInt(),
                thumbnails = NewPipeMapper.thumbnails(info.thumbnails),
            ),
            description = NewPipeMapper.plainText(info.description).takeIf { it.isNotBlank() },
            items = Page(NewPipeMapper.videos(info.relatedItems.orEmpty()), PageTokenCodec.encode(info.nextPage)),
        )
    }

    override suspend fun playlistItems(id: PlaylistId, page: PageToken): AppResult<Page<Video>> = call {
        val result = gateway.playlistItems(id, PageTokenCodec.decode(page))
        Page(NewPipeMapper.videos(result.items), PageTokenCodec.encode(result.next))
    }

    override suspend fun trending(category: TrendingCategory, page: PageToken?): AppResult<Page<Video>> = call {
        val newPipePage = page?.let(PageTokenCodec::decode)
        val result = gateway.kiosk(category.kioskId, newPipePage)
        Page(NewPipeMapper.videos(result.items), PageTokenCodec.encode(result.next))
    }

    // Runs on the extractor's IO thread.
    private fun extraction(id: VideoId): Extraction {
        cache.get(id)?.let { return it }
        val info = gateway.streamInfo(id)
        val poTokenExpiry = bridge.takeExpiry(id)
        val (streams, error) = try {
            StreamMapper.streamInfo(info, gateway.visionOsUserAgent(), poTokenExpiry) to null
        } catch (e: NoPlayableStreamsException) {
            null to e
        }
        return Extraction(info, clock.now(), streams, error).also { cache.put(id, it) }
    }

    private suspend fun <T> call(block: () -> T): AppResult<T> = appResultOf(ErrorMapper::map) {
        try {
            runInterruptible(dispatchers.io) { block() }
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            // A cancelled extraction fails with InterruptedIOException from the downloader: report cancellation.
            currentCoroutineContext().ensureActive()
            throw e
        }
    }

    internal val cachedExtractions: Int get() = cache.size
}

internal val TrendingCategory.kioskId: String
    get() = when (this) {
        TrendingCategory.Live -> "live"
        TrendingCategory.Music -> "trending_music"
        TrendingCategory.Gaming -> "trending_gaming"
        TrendingCategory.MoviesAndTrailers -> "trending_movies_and_shows"
        TrendingCategory.Podcasts -> "trending_podcasts_episodes"
    }

private fun SearchFilter.accepts(item: ContentItem): Boolean = when (this) {
    SearchFilter.All -> true
    SearchFilter.Videos -> item is ContentItem.VideoItem
    SearchFilter.Channels -> item is ContentItem.ChannelItem
    SearchFilter.Playlists -> item is ContentItem.PlaylistItem
}
