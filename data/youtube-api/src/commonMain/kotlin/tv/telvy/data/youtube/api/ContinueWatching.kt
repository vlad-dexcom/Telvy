package tv.telvy.data.youtube.api

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.model.Video

/** One card of the Continue watching row (continue-watching §3.1). */
public data class ContinueWatchingItem(
    val video: Video,
    /** Always resumable (§3.4 rule U); position is set (local seconds or fraction × duration). */
    val progress: WatchProgress,
    /** For a signed-in item: what removal needs. Null for guest items and for items not yet seen in history(). */
    val removal: HistoryRemoval?,
) {
    /** Titles, IDs and tokens are never printed (plan §3.8). */
    override fun toString(): String = "ContinueWatchingItem(fraction=${progress.fraction})"
}

public sealed interface ContinueWatchingState {
    /** Identity not known yet, or the first result for the identity is loading. */
    public data object Loading : ContinueWatchingState

    /** Unfinished videos of [accountId] (null = guest), newest first, at most the requested limit. */
    public data class Ready(val accountId: String?, val items: List<ContinueWatchingItem>) : ContinueWatchingState {
        override fun toString(): String = "Ready(guest=${accountId == null}, items=${items.size})"
    }

    /** The account's history could not be loaded (error type only is logged). The row is hidden. */
    public data class Failed(val accountId: String?, val error: AppError) : ContinueWatchingState {
        override fun toString(): String = "Failed(guest=${accountId == null}, error=${error::class.simpleName})"
    }
}

/**
 * Unfinished videos of the active identity (guest or signed-in account), continue-watching §3.4. Implemented by
 * `:feature:library` (DefaultContinueWatching). Methods never throw, except CancellationException.
 */
public interface ContinueWatchingSource {
    /**
     * Cold flow; each collector gets the current state and every change: identity change (Loading first), a
     * finished playback of that identity, a successful removal, refresh(). Several collectors share one load.
     */
    public fun observe(limit: Int = DEFAULT_LIMIT): Flow<ContinueWatchingState>

    /** Reloads the account history (no-op for a guest, whose rows are live). */
    public fun refresh()

    /**
     * Removes [item] from the history of [accountId] (null = guest), §3.4 "Removal". Fails with
     * AuthRequired(NotSignedIn) and changes nothing if [accountId] is no longer the active identity.
     */
    public suspend fun remove(accountId: String?, item: ContinueWatchingItem): AppResult<Unit>

    public companion object {
        public const val DEFAULT_LIMIT: Int = 20

        /** Always Ready(null, emptyList()); remove() fails with Unavailable(Unsupported). For tests and previews. */
        public val None: ContinueWatchingSource = object : ContinueWatchingSource {
            override fun observe(limit: Int): Flow<ContinueWatchingState> =
                flowOf(ContinueWatchingState.Ready(null, emptyList()))

            override fun refresh() = Unit

            override suspend fun remove(accountId: String?, item: ContinueWatchingItem): AppResult<Unit> =
                AppResult.Failure(AppError.Unavailable(UnavailableReason.Unsupported, "Continue watching unavailable"))

            override fun toString(): String = "ContinueWatchingSource.None"
        }
    }
}
