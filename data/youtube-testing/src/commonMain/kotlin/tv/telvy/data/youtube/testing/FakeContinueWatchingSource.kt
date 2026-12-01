package tv.telvy.data.youtube.testing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import tv.telvy.core.common.AppResult
import tv.telvy.data.youtube.api.ContinueWatchingItem
import tv.telvy.data.youtube.api.ContinueWatchingSource
import tv.telvy.data.youtube.api.ContinueWatchingState
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.concurrent.atomics.update

/**
 * Configurable [ContinueWatchingSource] for Home tests (continue-watching §3.2): [state] is what every collector sees
 * (the limit is recorded in [limits], not applied), [refresh] and [remove] are recorded, and [remove] answers with
 * [removeResult] after [removeGate] (if set) completes.
 */
@OptIn(ExperimentalAtomicApi::class)
public class FakeContinueWatchingSource(
    initial: ContinueWatchingState = ContinueWatchingState.Loading,
) : ContinueWatchingSource {
    public val state: MutableStateFlow<ContinueWatchingState> = MutableStateFlow(initial)

    private val refreshCount = AtomicInt(0)
    private val removed = AtomicReference(emptyList<Pair<String?, ContinueWatchingItem>>())
    private val requestedLimits = AtomicReference(emptyList<Int>())

    public val refreshes: Int get() = refreshCount.load()

    /** `(accountId, item)` of every [remove] call, in call order. */
    public val removals: List<Pair<String?, ContinueWatchingItem>> get() = removed.load()

    public val limits: List<Int> get() = requestedLimits.load()

    public var removeResult: AppResult<Unit> = AppResult.Success(Unit)

    /** When non-null, [remove] suspends after recording until it completes. */
    public var removeGate: CompletableDeferred<Unit>? = null

    override fun observe(limit: Int): Flow<ContinueWatchingState> {
        requestedLimits.update { it + limit }
        return state as StateFlow<ContinueWatchingState>
    }

    override fun refresh() {
        refreshCount.incrementAndFetch()
    }

    override suspend fun remove(accountId: String?, item: ContinueWatchingItem): AppResult<Unit> {
        removed.update { it + (accountId to item) }
        removeGate?.await()
        return removeResult
    }

    override fun toString(): String = "FakeContinueWatchingSource"
}
