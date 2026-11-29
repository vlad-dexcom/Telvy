package tv.telvy.data.youtube.newpipe

import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.TrendingCategory
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.ContractScenario
import tv.telvy.data.youtube.testing.YouTubeSourceContract
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * AC-19: [NewPipeYouTubeSource] passes the [YouTubeSourceContract] on recorded fixtures (`contract-<test>`).
 * `./gradlew :data:youtube-newpipe:liveSmokeTest` runs the same suite against real YouTube.
 */
class NewPipeYouTubeSourceContractTest : YouTubeSourceContract() {
    private var fixtureName = ""

    override val scenario = ContractScenario(
        searchQuery = "kurzgesagt",
        videoId = VideoId("dQw4w9WgXcQ"),
        missingVideoId = VideoId("aaaaaaaaaaa"),
        channelId = ChannelId("UCsXVk37bltHxD1rDPwtNM8Q"),
        playlistId = PlaylistId("PL2MI040U_GXobmpXtTwBF7oHBGT5BETSD"),
        trendingCategory = TrendingCategory.Live,
    )

    override val timeout: Duration = 3.minutes

    override fun onContractTest(name: String) {
        fixtureName = "contract-$name"
    }

    override fun createSource(): YouTubeSource = FixtureSupport.source(fixtureName).source
}
