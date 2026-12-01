@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.youtube.testing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.ContinueWatchingItem
import tv.telvy.data.youtube.api.ContinueWatchingSource
import tv.telvy.data.youtube.api.ContinueWatchingState
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.FeedSection
import tv.telvy.data.youtube.api.HistoryRemoval
import tv.telvy.data.youtube.api.HomeFeed
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.Rating
import tv.telvy.data.youtube.api.VideoAccountState
import tv.telvy.data.youtube.api.WatchProgress
import tv.telvy.data.youtube.api.WatchSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
        val section = FeedSection("Shelf", listOf(entry), null)
        homeFeedResults = mapOf(HomeTopic.ForYou to AppResult.Success(HomeFeed(emptyList(), listOf(section), next)))
        homeFeedPageResult = { AppResult.Success(HomeFeed(emptyList(), listOf(section), null)) }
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

            override suspend fun homeFeedPage(page: PageToken) =
                if (page == next) fake.homeFeedPage(page) else malformed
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

    @Test
    fun ac10HomeFeedRecordsTopicsAndCanBeGatedAcrossASignOut() = runTest {
        val fake = configured(signedIn = true)
        val gate = CompletableDeferred<Unit>()
        fake.homeFeedGate = gate
        val call = async { fake.homeFeed(HomeTopic.ForYou) }
        runCurrent()
        assertFalse(call.isCompleted, "not suspended at the gate")
        fake.signedIn = false
        gate.complete(Unit)
        val error = assertIs<AppResult.Failure>(call.await()).error
        assertEquals(AuthRequiredReason.NotSignedIn, assertIs<AppError.AuthRequired>(error).reason)
        fake.homeFeedGate = null
        fake.signedIn = true
        assertIs<AppResult.Failure>(fake.homeFeed(HomeTopic.Music))
        assertIs<AppResult.Success<HomeFeed>>(fake.homeFeedPage(next))
        assertEquals(listOf("homeFeed(ForYou)", "homeFeed(Music)", "homeFeedPage()"), fake.calls)
    }

    /** continue-watching §3.2: the removal is recorded by video only; the token stays out of `calls`. */
    @Test
    fun fakeRecordsRemovalsWithoutTheToken() = runTest {
        val fake = FakeAuthenticatedYouTube()
        val video = VideoId("dQw4w9WgXcQ")
        val removal = HistoryRemoval("secret-removal-token")
        assertIs<AppResult.Success<Unit>>(fake.removeFromHistory(video, removal))
        fake.removeFromHistoryResult = AppResult.Failure(AppError.Network("offline"))
        assertIs<AppError.Network>(assertIs<AppResult.Failure>(fake.removeFromHistory(video, removal)).error)
        assertEquals(listOf("removeFromHistory($video)", "removeFromHistory($video)"), fake.calls)
        assertEquals(listOf(removal, removal), fake.removals)
        assertFalse(fake.calls.any { "secret" in it })
    }

    @Test
    fun fakeContinueWatchingSourceRecordsAndGates() = runTest {
        val source = FakeContinueWatchingSource()
        assertEquals(ContinueWatchingState.Loading, source.observe(5).first())
        val item = ContinueWatchingItem(Fixtures.video, WatchProgress(0.5f, 30.seconds), removal = null)
        source.state.value = ContinueWatchingState.Ready("acct", listOf(item))
        assertEquals(listOf(item), assertIs<ContinueWatchingState.Ready>(source.observe().first()).items)
        source.refresh()
        val gate = CompletableDeferred<Unit>()
        source.removeGate = gate
        source.removeResult = AppResult.Failure(AppError.Network("offline"))
        val call = async { source.remove("acct", item) }
        runCurrent()
        assertFalse(call.isCompleted)
        gate.complete(Unit)
        assertIs<AppResult.Failure>(call.await())
        assertEquals(1, source.refreshes)
        assertEquals(listOf("acct" to item), source.removals)
        assertEquals(listOf(5, ContinueWatchingSource.DEFAULT_LIMIT), source.limits)
        assertEquals(ContinueWatchingState.Ready(null, emptyList()), ContinueWatchingSource.None.observe().first())
        assertIs<AppResult.Failure>(ContinueWatchingSource.None.remove(null, item))
        assertEquals("ContinueWatchingItem(fraction=0.5)", item.toString())
        assertEquals("Ready(guest=false, items=1)", source.state.value.toString())
    }

    private companion object {
        val next = PageToken("fake-next")
        val malformed = AppResult.Failure(AppError.Parsing("Malformed page token"))
    }
}
