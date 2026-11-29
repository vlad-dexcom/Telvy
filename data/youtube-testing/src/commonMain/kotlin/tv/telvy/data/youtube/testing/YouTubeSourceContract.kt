package tv.telvy.data.youtube.testing

import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.StreamInfo
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.SearchFilter
import tv.telvy.data.youtube.api.TrendingCategory
import tv.telvy.data.youtube.api.YouTubeSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** IDs and queries a [YouTubeSourceContract] run uses; fixture-backed sources need recordings for them. */
public data class ContractScenario(
    val searchQuery: String,
    /** A public, playable VOD with related items. */
    val videoId: VideoId,
    /** Well-formed ID of a video that does not exist. */
    val missingVideoId: VideoId,
    val channelId: ChannelId,
    /** A playlist short enough for its pages to end within [maxPages]. */
    val playlistId: PlaylistId,
    val trendingCategory: TrendingCategory = TrendingCategory.Live,
    val maxPages: Int = 5,
)

/**
 * Generic invariants every [YouTubeSource] implementation must satisfy (youtube-newpipe AC-19): results are
 * `Success` with consistent IDs, every URL is https, pages chain until `next == null`, and errors are `Failure`
 * values, never exceptions.
 */
@Suppress("TooManyFunctions")
public abstract class YouTubeSourceContract {
    protected abstract fun createSource(): YouTubeSource

    /** IDs/queries known to the fixtures (or to the fake). */
    protected abstract val scenario: ContractScenario

    /** Called before [createSource] with the contract test's name, e.g. to select that test's fixture recording. */
    protected open fun onContractTest(name: String) {}

    /** Virtual-time budget of one contract test; live implementations may raise it. */
    protected open val timeout: Duration = 1.minutes

    private fun contractTest(name: String, body: suspend (YouTubeSource) -> Unit): TestResult = runTest(
        timeout = timeout,
    ) {
        onContractTest(name)
        body(createSource())
    }

    @Test
    public fun searchReturnsItemsWithHttpsThumbnailsAndChainsPages(): TestResult = contractTest("search") { source ->
        var result = source.search(scenario.searchQuery, SearchFilter.All).success("search")
        assertTrue(result.items.isNotEmpty(), "search returned no items")
        result.items.forEach(::assertHttps)
        var pages = 1
        while (pages < 2) {
            val next = result.next ?: break
            result = source.search(scenario.searchQuery, SearchFilter.All, next).success("search page")
            result.items.forEach(::assertHttps)
            pages++
        }
    }

    @Test
    public fun searchSuggestionsAreNonBlank(): TestResult = contractTest("suggestions") { source ->
        source.searchSuggestions(scenario.searchQuery).success("searchSuggestions").forEach {
            assertTrue(it.isNotBlank())
        }
    }

    @Test
    public fun videoDetailsMatchTheRequestedId(): TestResult = contractTest("videoDetails") { source ->
        val details = source.videoDetails(scenario.videoId).success("videoDetails")
        assertEquals(scenario.videoId, details.video.id)
        assertTrue(details.video.title.isNotBlank(), "blank title")
        assertHttps(details.video)
        details.channel?.avatar?.forEach(::assertHttps)
    }

    @Test
    public fun streamsArePlayableHttpsWithAllowedHeaders(): TestResult = contractTest("streams") { source ->
        val streams = source.streams(scenario.videoId).success("streams")
        assertEquals(scenario.videoId, streams.videoId)
        val hasManifest = streams.hlsUrl != null || streams.dashUrl != null
        assertTrue(streams.video.isNotEmpty() || streams.audio.isNotEmpty() || hasManifest, "no playable stream")
        streamUrls(streams).forEach { assertTrue(it.startsWith("https://"), "stream URL is not https") }
        streams.requestHeaders.keys.forEach { name ->
            assertTrue(AllowedHeaders.any { it.equals(name, ignoreCase = true) }, "header $name not allowed")
        }
    }

    @Test
    public fun relatedItemsAreValid(): TestResult = contractTest("related") { source ->
        source.related(scenario.videoId).success("related").forEach(::assertHttps)
    }

    @Test
    public fun channelMatchesTheRequestedId(): TestResult = contractTest("channel") { source ->
        val channel = source.channel(scenario.channelId).success("channel")
        assertEquals(scenario.channelId, channel.channel.id)
        assertTrue(channel.channel.name.isNotBlank(), "blank channel name")
        (channel.channel.avatar + channel.banners).forEach(::assertHttps)
    }

    @Test
    public fun playlistPagesChainUntilNextIsNull(): TestResult = contractTest("playlist") { source ->
        val playlist = source.playlist(scenario.playlistId).success("playlist")
        assertEquals(scenario.playlistId, playlist.playlist.id)
        playlist.items.items.forEach(::assertHttps)
        var next = playlist.items.next
        var pages = 1
        while (next != null) {
            assertTrue(pages < scenario.maxPages, "playlist pages did not end within ${scenario.maxPages}")
            val page = source.playlistItems(scenario.playlistId, next).success("playlistItems")
            page.items.forEach(::assertHttps)
            next = page.next
            pages++
        }
    }

    @Test
    public fun trendingReturnsVideos(): TestResult = contractTest("trending") { source ->
        val page = source.trending(scenario.trendingCategory).success("trending")
        assertTrue(page.items.isNotEmpty(), "trending returned no videos")
        page.items.forEach(::assertHttps)
    }

    @Test
    public fun errorsAreFailuresNotExceptions(): TestResult = contractTest("errors") { source ->
        assertIs<AppResult.Failure>(source.videoDetails(scenario.missingVideoId), "missing video")
        val malformed = source.playlistItems(scenario.playlistId, PageToken("not-a-token"))
        assertIs<AppResult.Failure>(malformed, "malformed page token")
    }

    private fun <T> AppResult<T>.success(call: String): T = when (this) {
        is AppResult.Success -> value
        is AppResult.Failure -> fail("$call failed: ${error.describe()}")
    }

    private fun AppError.describe(): String = "${this::class.simpleName}: $message"

    private fun assertHttps(item: ContentItem) {
        when (item) {
            is ContentItem.VideoItem -> assertHttps(item.video)
            is ContentItem.ChannelItem -> item.channel.avatar.forEach(::assertHttps)
            is ContentItem.PlaylistItem -> item.playlist.thumbnails.forEach(::assertHttps)
        }
    }

    private fun assertHttps(video: Video) = video.thumbnails.forEach(::assertHttps)

    private fun assertHttps(thumbnail: Thumbnail) {
        assertTrue(thumbnail.url.startsWith("https://"), "thumbnail URL is not https")
    }

    private fun streamUrls(streams: StreamInfo): List<String> = streams.video.map { it.url } +
        streams.audio.map { it.url } + streams.subtitles.map { it.url } + listOfNotNull(streams.hlsUrl, streams.dashUrl)

    private companion object {
        val AllowedHeaders = setOf("User-Agent", "Referer", "Origin")
    }
}
