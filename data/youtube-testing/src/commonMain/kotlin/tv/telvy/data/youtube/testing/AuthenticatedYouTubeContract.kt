package tv.telvy.data.youtube.testing

import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.HistoryRemoval
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.Rating
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** IDs an [AuthenticatedYouTubeContract] run uses; fixture-backed implementations need recordings for them. */
public data class AuthenticatedScenario(
    /** A video the account can see and rate. */
    val videoId: VideoId,
    val channelId: ChannelId,
    /** A playlist of the account whose pages end within [maxPages]. */
    val playlistId: PlaylistId,
    val maxPages: Int = 5,
)

/**
 * Invariants for every [AuthenticatedYouTube] implementation (innertube AC-32): signed-out calls fail with
 * `AuthRequired(NotSignedIn)`, every thumbnail is https, titles are present, pages chain until `next == null`,
 * progress fractions are within 0..1, errors are `Failure` values (not exceptions), and `WatchSession.finish` is
 * idempotent.
 */
@Suppress("TooManyFunctions")
public abstract class AuthenticatedYouTubeContract {
    /** An implementation with a signed-in active account; runs inside the contract test's [TestScope]. */
    protected abstract suspend fun TestScope.createSignedIn(): AuthenticatedYouTube

    /** An implementation without an active account (guest). */
    protected abstract suspend fun TestScope.createSignedOut(): AuthenticatedYouTube

    protected abstract val scenario: AuthenticatedScenario

    /** Called before the factory with the contract test's name, e.g. to select that test's fixtures. */
    protected open fun onContractTest(name: String) {}

    /** Called after a test body completed, e.g. to assert that no unexpected request was sent. */
    protected open fun afterContractTest(name: String) {}

    protected open val timeout: Duration = 1.minutes

    /**
     * A [HistoryRemoval] of [scenario]'s video produced for another account than the signed-in one, or null when the
     * implementation cannot produce one (then [removalOfAnotherAccountIsRefused] checks nothing).
     */
    protected open fun removalOfAnotherAccount(): HistoryRemoval? = null

    private fun signedIn(name: String, body: suspend (AuthenticatedYouTube) -> Unit): TestResult =
        runTest(timeout = timeout) {
            onContractTest(name)
            body(createSignedIn())
            afterContractTest(name)
        }

    @Test
    public fun signedOutCallsFailWithAuthRequired(): TestResult = runTest(timeout = timeout) {
        onContractTest("signedOut")
        val youtube = createSignedOut()
        val video = scenario.videoId
        val results: List<AppResult<*>> = listOf(
            youtube.subscriptionsFeed(),
            youtube.recommendations(),
            youtube.history(),
            youtube.subscribedChannels(),
            youtube.myPlaylists(),
            youtube.playlistEntries(scenario.playlistId),
            youtube.saveTargets(video),
            youtube.addToPlaylist(scenario.playlistId, video),
            youtube.removeFromPlaylist(scenario.playlistId, video),
            youtube.videoState(video),
            youtube.setRating(video, Rating.Like),
            youtube.subscribe(scenario.channelId),
            youtube.unsubscribe(scenario.channelId),
            youtube.startWatchSession(video),
            youtube.homeFeed(),
            youtube.homeFeed(HomeTopic.Music),
            youtube.homeFeedPage(PageToken("not-a-token")),
            youtube.removeFromHistory(video, HistoryRemoval("not-a-removal")),
        )
        results.forEach { result ->
            val error = assertIs<AppResult.Failure>(result).error
            assertEquals(AuthRequiredReason.NotSignedIn, assertIs<AppError.AuthRequired>(error).reason)
        }
        afterContractTest("signedOut")
    }

    /** continue-watching §3.2: a removal produced for another account is refused before any request. */
    @Test
    public fun removalOfAnotherAccountIsRefused(): TestResult = signedIn("otherAccountRemoval") { youtube ->
        val removal = removalOfAnotherAccount() ?: return@signedIn
        val error = assertIs<AppResult.Failure>(youtube.removeFromHistory(scenario.videoId, removal)).error
        assertEquals(AuthRequiredReason.NotSignedIn, assertIs<AppError.AuthRequired>(error).reason)
    }

    @Test
    public fun subscriptionsFeedChainsPages(): TestResult = signedIn("subscriptions") { youtube ->
        val entries = chain("subscriptionsFeed") { youtube.subscriptionsFeed(it) }
        assertTrue(entries.isNotEmpty(), "empty subscriptions feed")
        entries.forEach(::assertValid)
    }

    @Test
    public fun recommendationsHaveSections(): TestResult = signedIn("recommendations") { youtube ->
        val page = youtube.recommendations().success("recommendations")
        assertTrue(page.items.isNotEmpty(), "no recommendation sections")
        page.items.forEach { section -> section.items.forEach(::assertValid) }
    }

    /** home-personalized §3.3 / AC-10: ≥ 1 section with valid IDs and https thumbnails; paging ends in time. */
    @Test
    public fun homeFeedHasSectionsAndPagingEnds(): TestResult = signedIn("homeFeed") { youtube ->
        var page = youtube.homeFeed(HomeTopic.ForYou).success("homeFeed")
        assertTrue(page.sections.isNotEmpty(), "no home sections")
        var pages = 1
        while (true) {
            page.sections.forEach { section -> section.items.forEach(::assertValid) }
            val next = page.next ?: break
            assertTrue(pages < scenario.maxPages, "homeFeed pages did not end within ${scenario.maxPages}")
            page = youtube.homeFeedPage(next).success("homeFeedPage")
            assertTrue(page.chips.isEmpty(), "chips on a later page")
            pages++
        }
    }

    @Test
    public fun historyHasValidProgress(): TestResult = signedIn("history") { youtube ->
        youtube.history().success("history").items.forEach(::assertValid)
    }

    @Test
    public fun subscribedChannelsAreValid(): TestResult = signedIn("channels") { youtube ->
        youtube.subscribedChannels().success("subscribedChannels").items.forEach { channel ->
            assertTrue(channel.name.isNotBlank(), "blank channel name")
            channel.avatar.forEach(::assertHttps)
        }
    }

    @Test
    public fun playlistsAndTheirEntriesChain(): TestResult = signedIn("playlists") { youtube ->
        youtube.myPlaylists().success("myPlaylists").items.forEach { it.thumbnails.forEach(::assertHttps) }
        chain("playlistEntries") { youtube.playlistEntries(scenario.playlistId, it) }.forEach(::assertValid)
    }

    @Test
    public fun videoStateMatchesTheVideo(): TestResult = signedIn("videoState") { youtube ->
        val state = youtube.videoState(scenario.videoId).success("videoState")
        assertEquals(scenario.videoId, state.video)
        state.progress?.let { assertTrue(it.fraction in 0f..1f) }
    }

    @Test
    public fun malformedPageTokensAreFailures(): TestResult = signedIn("malformedToken") { youtube ->
        assertIs<AppResult.Failure>(youtube.subscriptionsFeed(PageToken("not-a-token")))
        assertIs<AppResult.Failure>(youtube.sectionItems(PageToken("not-a-token")))
    }

    @Test
    public fun watchSessionFinishIsIdempotent(): TestResult = signedIn("watchSession") { youtube ->
        val session = youtube.startWatchSession(scenario.videoId).success("startWatchSession")
        assertEquals(scenario.videoId, session.video)
        session.onProgress(0.seconds, isPlaying = true).success("onProgress")
        session.finish(5.seconds).success("finish")
        session.finish(6.seconds).success("second finish")
    }

    private suspend fun chain(
        call: String,
        load: suspend (PageToken?) -> AppResult<Page<FeedEntry>>,
    ): List<FeedEntry> {
        val entries = mutableListOf<FeedEntry>()
        var page = load(null).success(call)
        entries += page.items
        var pages = 1
        while (true) {
            val next = page.next ?: break
            assertTrue(pages < scenario.maxPages, "$call pages did not end within ${scenario.maxPages}")
            page = load(next).success("$call page")
            entries += page.items
            pages++
        }
        return entries
    }

    private fun <T> AppResult<T>.success(call: String): T = when (this) {
        is AppResult.Success -> value
        is AppResult.Failure -> fail("$call failed: ${error::class.simpleName}: ${error.message}")
    }

    private fun assertValid(entry: FeedEntry) {
        entry.progress?.let { assertTrue(it.fraction in 0f..1f, "progress fraction out of range") }
        when (val item = entry.item) {
            is ContentItem.VideoItem -> {
                assertTrue(item.video.title.isNotBlank(), "blank video title")
                item.video.thumbnails.forEach(::assertHttps)
            }
            is ContentItem.ChannelItem -> item.channel.avatar.forEach(::assertHttps)
            is ContentItem.PlaylistItem -> item.playlist.thumbnails.forEach(::assertHttps)
        }
    }

    private fun assertHttps(thumbnail: Thumbnail) {
        assertTrue(thumbnail.url.startsWith("https://"), "thumbnail URL is not https")
    }
}
