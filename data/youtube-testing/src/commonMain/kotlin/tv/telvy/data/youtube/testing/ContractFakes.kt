package tv.telvy.data.youtube.testing

import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.UnavailableReason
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

/**
 * The [ContractScenario] and a [FakeYouTubeSource] configured to pass [YouTubeSourceContract], for contract tests of
 * the fake and of sources that wrap one (signed-in-streams AC-13).
 */
@Suppress("MagicNumber") // fixture values
public object ContractFakes {
    public val scenario: ContractScenario = ContractScenario(
        searchQuery = "query",
        videoId = Fixtures.video.id,
        missingVideoId = VideoId("aaaaaaaaaaa"),
        channelId = Fixtures.channel.id,
        playlistId = Fixtures.playlist.id,
    )

    /** A [FakeYouTubeSource] configured for [scenario]. */
    public fun fake(): FakeYouTubeSource = FakeYouTubeSource().apply {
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

    /** [fake] with the contract's not-found and page-token behaviour. */
    public fun source(fake: FakeYouTubeSource = fake()): YouTubeSource = object : YouTubeSource by fake {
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

    private val notFound = AppResult.Failure(AppError.Unavailable(UnavailableReason.NotFound, "Not configured"))
}
