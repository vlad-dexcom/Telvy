package tv.telvy.data.youtube.testing

import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.StreamInfo
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoCodec
import tv.telvy.core.model.VideoId
import tv.telvy.core.model.VideoStream
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.youtube.api.ChannelDetails
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.PlaylistPage
import tv.telvy.data.youtube.api.SearchResult
import tv.telvy.data.youtube.api.VideoDetails
import tv.telvy.data.youtube.api.YouTubeSource
import kotlin.test.Test
import kotlin.test.assertEquals

/** AC-19: a configured FakeYouTubeSource passes the YouTubeSourceContract. */
class FakeYouTubeSourceContractTest : YouTubeSourceContract() {
    override val scenario = ContractScenario(
        searchQuery = "query",
        videoId = Fixtures.video.id,
        missingVideoId = VideoId("aaaaaaaaaaa"),
        channelId = Fixtures.channel.id,
        playlistId = Fixtures.playlist.id,
    )

    private val fake = FakeYouTubeSource().apply {
        val video = Fixtures.video
        searchResult = AppResult.Success(
            SearchResult(
                listOf(ContentItem.VideoItem(video), ContentItem.ChannelItem(Fixtures.channel, null, 1)),
                null,
                null,
                false,
            ),
        )
        searchSuggestionsResult = AppResult.Success(listOf("query one", "query two"))
        videoDetailsResult = AppResult.Success(
            VideoDetails(video, "text", 1, Fixtures.channel, emptyList(), null, emptyList(), false),
        )
        streamsResult = AppResult.Success(
            StreamInfo(
                video.id,
                listOf(
                    VideoStream("https://r.googlevideo.com/v", VideoCodec.VP9, 1920, 1080, 30, 1, false, "video/webm"),
                ),
                emptyList(),
                emptyList(),
                null,
                null,
                requestHeaders = mapOf("User-Agent" to "ua"),
            ),
        )
        relatedResult = AppResult.Success(listOf(ContentItem.PlaylistItem(Fixtures.playlist)))
        channelResult =
            AppResult.Success(ChannelDetails(Fixtures.channel, "@sample", "", emptyList(), false, emptyList()))
        playlistResult =
            AppResult.Success(PlaylistPage(Fixtures.playlist, null, Page(listOf(video), PageToken("next"))))
        playlistItemsResult = AppResult.Success(Page(listOf(video), null))
        trendingResult = AppResult.Success(Page(listOf(video.copy(isLive = true)), null))
    }

    override fun createSource(): YouTubeSource = object : YouTubeSource by fake {
        override suspend fun videoDetails(id: VideoId): AppResult<VideoDetails> =
            if (id == scenario.missingVideoId) notFound else fake.videoDetails(id)

        override suspend fun playlistItems(id: PlaylistId, page: PageToken): AppResult<Page<Video>> =
            if (page.value != "next") {
                AppResult.Failure(
                    AppError.Parsing("Malformed page token")
                )
            } else {
                fake.playlistItems(id, page)
            }
    }

    @Test
    fun fakeRecordsCallsAndDefaultsToNotFound() = kotlinx.coroutines.test.runTest {
        val unconfigured = FakeYouTubeSource()
        assertEquals(notFound, unconfigured.channel(ChannelId("UCuAXFkgsw1L7xaCfnd5JJOw")))
        unconfigured.playlist(PlaylistId("PLabc"))
        assertEquals(listOf("channel(UCuAXFkgsw1L7xaCfnd5JJOw)", "playlist(PLabc)"), unconfigured.calls)
        val playlist: Playlist = Fixtures.playlist
        assertEquals(emptyList(), playlist.thumbnails)
    }

    private companion object {
        val notFound = AppResult.Failure(AppError.Unavailable(UnavailableReason.NotFound, "Not configured"))
    }
}
