package tv.telvy.data.youtube.testing

import kotlinx.coroutines.CompletableDeferred
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.AgeGatedPlayback
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.FeedSection
import tv.telvy.data.youtube.api.HistoryRemoval
import tv.telvy.data.youtube.api.HomeFeed
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.PlaylistMembership
import tv.telvy.data.youtube.api.Rating
import tv.telvy.data.youtube.api.StreamDeobfuscator
import tv.telvy.data.youtube.api.VideoAccountState
import tv.telvy.data.youtube.api.WatchSession
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.update
import kotlin.time.Duration

/** A call recorded by a [FakeAuthenticatedYouTube] watch session. */
public sealed interface WatchReport {
    public val video: VideoId

    public data class Progress(override val video: VideoId, val position: Duration, val isPlaying: Boolean) :
        WatchReport

    public data class Seek(override val video: VideoId, val from: Duration, val to: Duration) : WatchReport

    public data class Finish(override val video: VideoId, val position: Duration) : WatchReport
}

/**
 * Configurable in-memory [AuthenticatedYouTube] for feature tests; records calls as `method(arg, …)` strings.
 * While [signedIn] is false every method returns `Failure(AuthRequired(NotSignedIn))`. Data results default to
 * `Failure(Unavailable(NotFound))` until configured; actions default to `Success`. Page tokens are ignored: each
 * method returns its one result. A successful [startWatchSession] returns a session that records into
 * [watchReports] (its `finish` is idempotent).
 *
 * `homeFeed(<topic>)` and `homeFeedPage()` (home-personalized §3.3) answer from [homeFeedResults] and
 * [homeFeedPageResult]. While [homeFeedGate] is set, both calls are recorded and then suspend until the gate completes;
 * the result (and the signed-in check) is read after the gate, so a test can race an account switch.
 */
@OptIn(ExperimentalAtomicApi::class)
@Suppress("TooManyFunctions")
public class FakeAuthenticatedYouTube : AuthenticatedYouTube {
    private val recorded = AtomicReference(emptyList<String>())
    private val reports = AtomicReference(emptyList<WatchReport>())

    public var signedIn: Boolean = true
    public val calls: List<String> get() = recorded.load()
    public val watchReports: List<WatchReport> get() = reports.load()

    public var subscriptionsFeedResult: AppResult<Page<FeedEntry>> = notConfigured
    public var recommendationsResult: AppResult<Page<FeedSection>> = notConfigured
    public var sectionItemsResult: AppResult<Page<FeedEntry>> = notConfigured
    public var historyResult: AppResult<Page<FeedEntry>> = notConfigured
    public var subscribedChannelsResult: AppResult<Page<Channel>> = notConfigured
    public var myPlaylistsResult: AppResult<Page<Playlist>> = notConfigured
    public var playlistEntriesResult: AppResult<Page<FeedEntry>> = notConfigured
    public var saveTargetsResult: AppResult<List<PlaylistMembership>> = notConfigured
    public var addToPlaylistResult: AppResult<Unit> = done
    public var removeFromPlaylistResult: AppResult<Unit> = done
    public var videoStateResult: AppResult<VideoAccountState> = notConfigured
    public var setRatingResult: AppResult<Unit> = done
    public var subscribeResult: AppResult<Unit> = done
    public var homeFeedResults: Map<HomeTopic, AppResult<HomeFeed>> = emptyMap()
    public var homeFeedPageResult: (PageToken) -> AppResult<HomeFeed> = { notConfigured }

    /** When non-null, `homeFeed`/`homeFeedPage` suspend after recording until it completes. */
    public var homeFeedGate: CompletableDeferred<Unit>? = null
    public var unsubscribeResult: AppResult<Unit> = done

    /** Result of [removeFromHistory] (continue-watching §3.2); recorded as `removeFromHistory(<video>)`. */
    public var removeFromHistoryResult: AppResult<Unit> = done
    private val removalsSeen = AtomicReference(emptyList<HistoryRemoval>())

    /** The removals passed to [removeFromHistory], in call order (kept out of [calls]: tokens are never printed). */
    public val removals: List<HistoryRemoval> get() = removalsSeen.load()

    /** `Success` → a recording [WatchSession]; a `Failure` is returned as is. */
    public var startWatchSessionResult: AppResult<Unit> = done

    /** Result of [ageGatedPlayback] (signed-in-streams §3.5); recorded as `ageGatedPlayback(<video>)`. */
    public var ageGatedPlaybackResult: (VideoId) -> AppResult<AgeGatedPlayback> = { notConfigured }

    /** When non-null, [ageGatedPlayback] suspends after recording until it completes (concurrency tests). */
    public var ageGatedPlaybackGate: CompletableDeferred<Unit>? = null

    /** Number of [ageGatedPlayback] calls. */
    public val ageGatedPlaybackCalls: Int get() = calls.count { it.startsWith("ageGatedPlayback(") }

    override suspend fun subscriptionsFeed(page: PageToken?): AppResult<Page<FeedEntry>> =
        record("subscriptionsFeed(${page != null})", subscriptionsFeedResult)

    override suspend fun recommendations(page: PageToken?): AppResult<Page<FeedSection>> =
        record("recommendations(${page != null})", recommendationsResult)

    override suspend fun homeFeed(topic: HomeTopic): AppResult<HomeFeed> =
        gated("homeFeed($topic)") { homeFeedResults[topic] ?: notConfigured }

    override suspend fun homeFeedPage(page: PageToken): AppResult<HomeFeed> =
        gated("homeFeedPage()") { homeFeedPageResult(page) }

    override suspend fun sectionItems(page: PageToken): AppResult<Page<FeedEntry>> =
        record("sectionItems()", sectionItemsResult)

    override suspend fun history(page: PageToken?): AppResult<Page<FeedEntry>> =
        record("history(${page != null})", historyResult)

    override suspend fun subscribedChannels(page: PageToken?): AppResult<Page<Channel>> =
        record("subscribedChannels(${page != null})", subscribedChannelsResult)

    override suspend fun myPlaylists(page: PageToken?): AppResult<Page<Playlist>> =
        record("myPlaylists(${page != null})", myPlaylistsResult)

    override suspend fun playlistEntries(id: PlaylistId, page: PageToken?): AppResult<Page<FeedEntry>> =
        record("playlistEntries($id, ${page != null})", playlistEntriesResult)

    override suspend fun saveTargets(video: VideoId): AppResult<List<PlaylistMembership>> =
        record("saveTargets($video)", saveTargetsResult)

    override suspend fun addToPlaylist(playlist: PlaylistId, video: VideoId): AppResult<Unit> =
        record("addToPlaylist($playlist, $video)", addToPlaylistResult)

    override suspend fun removeFromPlaylist(playlist: PlaylistId, video: VideoId): AppResult<Unit> =
        record("removeFromPlaylist($playlist, $video)", removeFromPlaylistResult)

    override suspend fun videoState(video: VideoId): AppResult<VideoAccountState> =
        record("videoState($video)", videoStateResult)

    override suspend fun setRating(video: VideoId, rating: Rating): AppResult<Unit> =
        record("setRating($video, $rating)", setRatingResult)

    override suspend fun subscribe(channel: ChannelId): AppResult<Unit> = record("subscribe($channel)", subscribeResult)

    override suspend fun unsubscribe(channel: ChannelId): AppResult<Unit> =
        record("unsubscribe($channel)", unsubscribeResult)

    override suspend fun startWatchSession(video: VideoId): AppResult<WatchSession> =
        when (val result = record("startWatchSession($video)", startWatchSessionResult)) {
            is AppResult.Success -> AppResult.Success(RecordingSession(video))
            is AppResult.Failure -> result
        }

    override suspend fun removeFromHistory(video: VideoId, removal: HistoryRemoval): AppResult<Unit> {
        removalsSeen.update { it + removal }
        return record("removeFromHistory($video)", removeFromHistoryResult)
    }

    override suspend fun ageGatedPlayback(
        video: VideoId,
        deobfuscator: StreamDeobfuscator,
    ): AppResult<AgeGatedPlayback> {
        recorded.update { it + "ageGatedPlayback($video)" }
        ageGatedPlaybackGate?.await()
        return if (signedIn) ageGatedPlaybackResult(video) else signedOut
    }

    private fun <T> record(call: String, result: AppResult<T>): AppResult<T> {
        recorded.update { it + call }
        return if (signedIn) result else signedOut
    }

    private suspend fun <T> gated(call: String, result: () -> AppResult<T>): AppResult<T> {
        recorded.update { it + call }
        homeFeedGate?.await()
        return if (signedIn) result() else signedOut
    }

    private inner class RecordingSession(override val video: VideoId) : WatchSession {
        private var finished = false

        override suspend fun onProgress(position: Duration, isPlaying: Boolean): AppResult<Unit> =
            report(WatchReport.Progress(video, position, isPlaying))

        override suspend fun onSeek(from: Duration, to: Duration): AppResult<Unit> =
            report(WatchReport.Seek(video, from, to))

        override suspend fun finish(position: Duration): AppResult<Unit> =
            report(WatchReport.Finish(video, position)).also { if (it is AppResult.Success) finished = true }

        private fun report(report: WatchReport): AppResult<Unit> = when {
            finished -> done
            !signedIn -> signedOut
            else -> {
                reports.update { it + report }
                done
            }
        }
    }

    private companion object {
        val notConfigured = AppResult.Failure(AppError.Unavailable(UnavailableReason.NotFound, "Not configured"))
        val signedOut = AppResult.Failure(AppError.AuthRequired(AuthRequiredReason.NotSignedIn, "Not signed in"))
        val done = AppResult.Success(Unit)
    }
}
