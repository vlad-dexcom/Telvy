package tv.telvy.data.youtube.testing

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.FeedSection
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.Rating
import tv.telvy.data.youtube.api.VideoAccountState
import tv.telvy.data.youtube.api.WatchProgress
import tv.telvy.data.youtube.api.WatchSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds

/** innertube AC-32: a configured FakeAuthenticatedYouTube passes the AuthenticatedYouTubeContract. */
class FakeAuthenticatedYouTubeContractTest : AuthenticatedYouTubeContract() {
    override val scenario = AuthenticatedScenario(Fixtures.video.id, Fixtures.channel.id, Fixtures.playlist.id)

    private fun configured(signedIn: Boolean) = FakeAuthenticatedYouTube().apply {
        this.signedIn = signedIn
        val entry = FeedEntry(ContentItem.VideoItem(Fixtures.video), WatchProgress(0.5f))
        subscriptionsFeedResult = AppResult.Success(Page(listOf(entry), null))
        recommendationsResult = AppResult.Success(Page(listOf(FeedSection("Shelf", listOf(entry), null)), null))
        historyResult = AppResult.Success(Page(listOf(entry), null))
        subscribedChannelsResult = AppResult.Success(Page(listOf(Fixtures.channel), null))
        myPlaylistsResult = AppResult.Success(Page(listOf(Fixtures.playlist), null))
        playlistEntriesResult = AppResult.Success(Page(listOf(entry), null))
        videoStateResult = AppResult.Success(
            VideoAccountState(Fixtures.video.id, Rating.Like, Fixtures.channel.id, true, false, null),
        )
    }

    override suspend fun TestScope.createSignedIn(): AuthenticatedYouTube {
        val fake = configured(signedIn = true)
        return object : AuthenticatedYouTube by fake {
            override suspend fun subscriptionsFeed(page: PageToken?) =
                if (page == null) fake.subscriptionsFeed(null) else malformed

            override suspend fun sectionItems(page: PageToken) = malformed
        }
    }

    override suspend fun TestScope.createSignedOut(): AuthenticatedYouTube = configured(signedIn = false)

    @Test
    fun fakeRecordsCallsAndWatchReports() = runTest {
        val fake = FakeAuthenticatedYouTube()
        val video = VideoId("dQw4w9WgXcQ")
        val session = assertIs<AppResult.Success<WatchSession>>(fake.startWatchSession(video)).value
        session.onProgress(1.seconds, isPlaying = true)
        session.finish(2.seconds)
        session.finish(3.seconds)
        assertEquals(2, fake.watchReports.size)
        fake.signedIn = false
        val error = assertIs<AppResult.Failure>(fake.setRating(video, Rating.Like)).error
        assertEquals(AuthRequiredReason.NotSignedIn, assertIs<AppError.AuthRequired>(error).reason)
        assertEquals(listOf("startWatchSession($video)", "setRating($video, Like)"), fake.calls)
    }

    private companion object {
        val malformed = AppResult.Failure(AppError.Parsing("Malformed page token"))
    }
}
