package tv.telvy.feature.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.common.Log
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.ContinueWatchingItem
import tv.telvy.data.youtube.api.ContinueWatchingSource
import tv.telvy.data.youtube.api.ContinueWatchingState
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.HistoryRemoval
import tv.telvy.data.youtube.api.WatchProgress
import tv.telvy.feature.library.DefaultPlaybackHistory.Companion.COMPLETED_FRACTION
import tv.telvy.feature.library.DefaultPlaybackHistory.Companion.CompletedMargin
import tv.telvy.feature.library.DefaultPlaybackHistory.Companion.MinResume
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * [ContinueWatchingSource] of the active identity (continue-watching §3.4): the guest's local rows, or the signed-in
 * account's first `history()` page merged with this device's local rows of that account. All work runs on [scope]
 * (the app scope); [youtube] is resolved only for a signed-in identity (library AC-27).
 *
 * The signed-in identity's state (last page, pending videos) lives as long as that identity is active, not as long as
 * someone collects: finished recordings are tracked on [scope] even while nobody observes, and a collector that
 * subscribes again gets the same pending videos (PR-C2, #78 review). It is dropped on every identity change.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@Suppress("LongParameterList", "TooManyFunctions") // Signature fixed by the spec (continue-watching §3.4).
public class DefaultContinueWatching(
    private val youtube: suspend () -> AuthenticatedYouTube,
    private val auth: AuthRepository,
    private val local: LocalWatchHistory,
    private val changes: HistoryChanges,
    private val clock: Clock,
    private val scope: CoroutineScope,
) : ContinueWatchingSource {
    /** The identity: [Unknown] while the account state loads, else the account ID (null = guest). */
    private sealed interface Identity {
        data object Unknown : Identity

        data class Known(val accountId: String?) : Identity
    }

    /** State of the signed-in identity being shown; replaced on every identity change. */
    private data class Session(
        val accountId: String,
        val page: List<FeedEntry>? = null,
        /** When the fetch that returned [page] started. */
        val pageStart: Instant? = null,
        val error: AppError? = null,
        /** Videos whose recording finished in this process for this identity, with the finish time. */
        val pending: Map<VideoId, Instant> = emptyMap(),
    )

    private val refreshes =
        MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val session = MutableStateFlow<Session?>(null)

    /** Removed videos per owner with the removal time, for this process (§3.4 "Removal"). */
    private val suppressed = MutableStateFlow<Map<HistoryOwner, Map<VideoId, Instant>>>(emptyMap())
    private val removalLocksGuard = Mutex()
    private val removalLocks = mutableMapOf<Pair<HistoryOwner, VideoId>, Mutex>()

    init {
        // The signed-in identity's session follows the identity, not the collectors.
        scope.launch {
            identities().collect { identity ->
                val accountId = (identity as? Identity.Known)?.accountId
                session.update { current ->
                    when {
                        accountId == null -> null
                        current?.accountId == accountId -> current
                        else -> Session(accountId)
                    }
                }
            }
        }
        scope.launch {
            changes.recordingFinished.collect { event ->
                val accountId = session.value?.accountId ?: return@collect
                if (event.owner != HistoryOwner.account(accountId)) return@collect
                val now = clock.now()
                updateSession(accountId) { it.copy(pending = it.pending + (event.video to now)) }
            }
        }
    }

    private val shared: StateFlow<ContinueWatchingState> = identities()
        .flatMapLatest { identity ->
            when (identity) {
                Identity.Unknown -> flowOf(ContinueWatchingState.Loading)
                is Identity.Known -> {
                    val accountId = identity.accountId
                    val rows = if (accountId == null) guest() else account(accountId)
                    rows.onStart { emit(ContinueWatchingState.Loading) }
                }
            }
        }
        .stateIn(scope, SharingStarted.WhileSubscribed(0, 0), ContinueWatchingState.Loading)

    override fun observe(limit: Int): Flow<ContinueWatchingState> = shared.map { state ->
        if (state is ContinueWatchingState.Ready) state.copy(items = state.items.take(limit)) else state
    }.distinctUntilChanged()

    override fun refresh() {
        refreshes.tryEmit(Unit)
    }

    override fun toString(): String = "DefaultContinueWatching"

    private fun identities(): Flow<Identity> = combine(auth.loadState, auth.activeAccount) { load, account ->
        if (load == AuthLoadState.Loading) Identity.Unknown else Identity.Known(account?.id)
    }.distinctUntilChanged()

    /** Step 1: never read the identity while the account state is loading. */
    private suspend fun activeAccountId(): String? {
        auth.loadState.first { it != AuthLoadState.Loading }
        return auth.activeAccount.value?.id
    }

    // ---- Guest

    private fun guest(): Flow<ContinueWatchingState> =
        combine(local.observe(HistoryOwner.Guest, LOCAL_ROWS), suppressed) { rows, removed ->
            guestItems(rows, removed[HistoryOwner.Guest].orEmpty())
        }

    private fun guestItems(rows: List<LocalWatchEntry>, hidden: Map<VideoId, Instant>): ContinueWatchingState {
        val items = rows.sortedByDescending { it.updatedAt }
            .filterNot { row -> hidden[row.video]?.let { row.updatedAt <= it } == true }
            .mapNotNull { row -> row.toItem(row.video(), removal = null) }
        return ContinueWatchingState.Ready(null, items)
    }

    // ---- Signed-in account

    private fun account(accountId: String): Flow<ContinueWatchingState> = channelFlow {
        val owner = HistoryOwner.account(accountId)
        // A collector that subscribes again keeps the identity's page and pending videos (see the class KDoc).
        session.update { current -> if (current?.accountId == accountId) current else Session(accountId) }
        val finishes = changes.recordingFinished.filter { it.owner == owner }
        launch {
            merge(flowOf(Unit), refreshes, finishes.debounce(RefetchDelay)).collectLatest { fetch(accountId) }
        }
        combine(local.observe(owner, LOCAL_ROWS), session, suppressed) { rows, current, removed ->
            val state = current?.takeIf { it.accountId == accountId } ?: return@combine null
            merged(state, rows, removed[owner].orEmpty())
        }.collect { it?.let { state -> send(state) } }
    }

    private inline fun updateSession(accountId: String, change: (Session) -> Session) {
        session.update { current -> if (current?.accountId == accountId) change(current) else current }
    }

    /** One `history()` load for [accountId]; applied only while that identity is still shown. */
    private suspend fun fetch(accountId: String): AppResult<List<FeedEntry>> {
        val start = clock.now()
        return when (val result = quietly { youtube().history() }) {
            is AppResult.Success -> {
                applyPage(accountId, result.value.items, start)
                AppResult.Success(result.value.items)
            }
            is AppResult.Failure -> {
                applyFailure(accountId, result.error)
                result
            }
        }
    }

    private fun applyPage(accountId: String, items: List<FeedEntry>, start: Instant) {
        val listed = items.mapNotNullTo(mutableSetOf()) { (it.item as? ContentItem.VideoItem)?.video?.id }
        updateSession(accountId) { current ->
            // A video stops being pending once a fetch that started after its recording finished lists it.
            val pending = current.pending.filterNot { (video, finishedAt) -> video in listed && finishedAt <= start }
            current.copy(page = items, pageStart = start, error = null, pending = pending)
        }
    }

    private suspend fun applyFailure(accountId: String, error: AppError) {
        // An identity change ends this load: the change handler shows the new identity.
        val switched = error is AppError.AuthRequired && error.reason == AuthRequiredReason.NotSignedIn &&
            activeAccountId() != accountId
        if (switched) return
        Log.w(TAG) { "History load failed: ${error::class.simpleName}" }
        updateSession(accountId) { current -> if (current.page == null) current.copy(error = error) else current }
    }

    /** §3.4 step 3: pending videos first, then the server order; rule U; each video at most once. */
    private fun merged(
        state: Session,
        rows: List<LocalWatchEntry>,
        removed: Map<VideoId, Instant>,
    ): ContinueWatchingState {
        val page = state.page ?: return state.error?.let { ContinueWatchingState.Failed(state.accountId, it) }
            ?: ContinueWatchingState.Loading
        val localByVideo = rows.associateBy { it.video }
        val server = LinkedHashMap<VideoId, FeedEntry>()
        page.forEach { entry ->
            val video = (entry.item as? ContentItem.VideoItem)?.video
            if (video != null && !video.isLive && video.id !in server) server[video.id] = entry
        }
        val pending = pendingItems(state, localByVideo, server)
        val pendingIds = pending.mapTo(mutableSetOf()) { it.video.id }
        val fromServer = server.values.filter { (it.item as ContentItem.VideoItem).video.id !in pendingIds }
            .mapNotNull { serverEntryItem(it, localByVideo, state.pageStart ?: Instant.DISTANT_PAST) }
        val items = (pending + fromServer).filterNot { item ->
            val removedAt = removed[item.video.id]
            // A new recording (a local row written after the removal) brings the video back.
            removedAt != null && localByVideo[item.video.id]?.let { it.updatedAt > removedAt } != true
        }
        return ContinueWatchingState.Ready(state.accountId, items)
    }

    /** Pending videos, newest local row first, with the server item's video and removal when the page has it. */
    private fun pendingItems(
        state: Session,
        localByVideo: Map<VideoId, LocalWatchEntry>,
        server: Map<VideoId, FeedEntry>,
    ): List<ContinueWatchingItem> = state.pending.keys.mapNotNull { localByVideo[it] }
        .filterNot { it.isCompleted }
        .sortedByDescending { it.updatedAt }
        .mapNotNull { row ->
            val entry = server[row.video]
            val video = (entry?.item as? ContentItem.VideoItem)?.video ?: row.video()
            row.toItem(video, entry?.removal)
        }

    /** The account's local row wins while it is newer than the fetch that returned the page. */
    private fun serverEntryItem(
        entry: FeedEntry,
        localByVideo: Map<VideoId, LocalWatchEntry>,
        pageStart: Instant,
    ): ContinueWatchingItem? {
        val video = (entry.item as ContentItem.VideoItem).video
        val row = localByVideo[video.id]
        return if (row != null && row.updatedAt >= pageStart) {
            row.toItem(video.copy(duration = row.duration ?: video.duration), entry.removal)
        } else {
            entry.progress?.let { progress -> serverItem(video, progress, entry.removal) }
        }
    }

    private fun serverItem(video: Video, progress: WatchProgress, removal: HistoryRemoval?): ContinueWatchingItem? {
        val total = video.duration?.takeIf { it.isPositive() } ?: return null
        val position = progress.position ?: (total * progress.fraction.toDouble()).inWholeMilliseconds.milliseconds
        return item(video, position, total, removal)
    }

    private fun LocalWatchEntry.toItem(video: Video, removal: HistoryRemoval?): ContinueWatchingItem? {
        val total = (duration ?: video.duration)?.takeIf { it.isPositive() } ?: return null
        return item(video, position, total, removal)
    }

    private fun item(video: Video, position: Duration, total: Duration, removal: HistoryRemoval?) =
        if (isUnfinished(video.isLive, position, total)) {
            ContinueWatchingItem(video, WatchProgress((position / total).toFloat(), position), removal)
        } else {
            null
        }

    // ---- Removal

    override suspend fun remove(accountId: String?, item: ContinueWatchingItem): AppResult<Unit> {
        val video = item.video.id
        val active = activeAccountId()
        if (active != accountId) return notSignedIn()
        val owner = accountId?.let(HistoryOwner::account) ?: HistoryOwner.Guest
        return removalLock(owner, video).withLock {
            when {
                activeAccountId() != accountId -> notSignedIn()
                isSuppressed(owner, video) -> AppResult.Success(Unit)
                accountId == null -> quietly {
                    local.remove(owner, video)
                    suppress(owner, video)
                    AppResult.Success(Unit)
                }
                else -> removeFromAccount(accountId, owner, item)
            }
        }
    }

    @Suppress("ReturnCount")
    private suspend fun removeFromAccount(
        accountId: String,
        owner: HistoryOwner,
        item: ContinueWatchingItem,
    ): AppResult<Unit> {
        val video = item.video.id
        val removal = item.removal ?: run {
            // A local-only item: one fetch, in case YouTube now lists it with its removal.
            val page = fetch(accountId)
            if (page is AppResult.Failure) return page
            (page as AppResult.Success).value.firstOrNull {
                (it.item as? ContentItem.VideoItem)?.video?.id == video
            }?.removal
        } ?: return AppResult.Failure(
            AppError.Unavailable(UnavailableReason.Unsupported, "Continue watching: no history removal"),
        )
        val result = quietly { youtube().removeFromHistory(video, removal) }
        if (result is AppResult.Failure) {
            Log.w(TAG) { "History removal failed: ${result.error::class.simpleName}" }
            return result
        }
        suppress(owner, video)
        updateSession(accountId) { it.copy(pending = it.pending - video) }
        return quietly {
            local.remove(owner, video)
            AppResult.Success(Unit)
        }
    }

    /** Remembers [video] as removed; at most [MAX_SUPPRESSED] per owner, the oldest removal is forgotten first. */
    private fun suppress(owner: HistoryOwner, video: VideoId) {
        val now = clock.now()
        suppressed.update { all ->
            val entries = (all[owner].orEmpty() - video) + (video to now)
            val bounded = if (entries.size <= MAX_SUPPRESSED) {
                entries
            } else {
                entries.entries.sortedBy { it.value }.takeLast(MAX_SUPPRESSED).associate { it.key to it.value }
            }
            all + (owner to bounded)
        }
    }

    /** Removed in this process and not recorded again since (a local row newer than the removal). */
    private suspend fun isSuppressed(owner: HistoryOwner, video: VideoId): Boolean {
        val removedAt = suppressed.value[owner]?.get(video) ?: return false
        val row = local.get(owner, video)
        return row == null || row.updatedAt <= removedAt
    }

    private suspend fun removalLock(owner: HistoryOwner, video: VideoId): Mutex =
        removalLocksGuard.withLock { removalLocks.getOrPut(owner to video) { Mutex() } }

    private fun notSignedIn(): AppResult.Failure =
        AppResult.Failure(AppError.AuthRequired(AuthRequiredReason.NotSignedIn, "Continue watching: identity changed"))

    public companion object {
        /** Delay of the history reload after a finished playback, so YouTube counts the final watch time first. */
        public val RefetchDelay: Duration = 2.seconds

        private const val LOCAL_ROWS = 200

        /** Removed videos remembered per owner (§3.4 "Removal"); older ones may come back on an inconsistent page. */
        internal const val MAX_SUPPRESSED = 100
        private const val TAG = "ContinueWatching"

        /** §3.4 rule U, with DefaultPlaybackHistory's resume constants. */
        internal fun isUnfinished(isLive: Boolean, position: Duration, total: Duration): Boolean =
            !isLive && total.isPositive() && position >= MinResume && position <= total - CompletedMargin &&
                position / total < COMPLETED_FRACTION
    }
}

private fun LocalWatchEntry.video(): Video = Video(
    id = video,
    title = title,
    channel = channel,
    duration = duration,
    viewCount = null,
    publishedAt = null,
    thumbnails = derivedThumbnails(video),
    isLive = false,
)

/** Runs [block]; any exception except cancellation becomes a Failure logged by type only (methods never throw). */
@Suppress("TooGenericExceptionCaught")
private suspend fun <T> quietly(block: suspend () -> AppResult<T>): AppResult<T> = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Log.w("ContinueWatching") { "Failed: ${e::class.simpleName}" }
    AppResult.Failure(AppError.Unknown("Continue watching failed (${e::class.simpleName})"))
}
