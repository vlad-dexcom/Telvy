package tv.telvy.core.ui

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import kotlin.coroutines.cancellation.CancellationException

/** A page-loaded list; [Immutable] so rows re-created with equal content skip recomposition (tv-performance AC-32). */
@Immutable
public data class PagedList<out T>(
    val items: List<T>,
    val isLoading: Boolean,
    /** Error of the last load; items loaded so far are kept. */
    val error: AppError?,
    val endReached: Boolean,
) {
    public val canLoadMore: Boolean get() = !isLoading && error == null && !endReached

    public companion object {
        private val Initial = PagedList<Nothing>(emptyList(), isLoading = false, error = null, endReached = false)

        public fun <T> initial(): PagedList<T> = Initial
    }
}

public data class PageResult<out T, out C>(val items: List<T>, val next: C?)

/**
 * Sequential pager over an opaque cursor [C] (features use PageToken). One load at a time; loadNext() while loading
 * is ignored; refresh() cancels an in-flight load and starts from the first page. Items are de-duplicated by [key]
 * across pages (YouTube continuations sometimes repeat items). CancellationException is never stored as error.
 */
public class Pager<T, C>(
    private val scope: CoroutineScope,
    private val key: (T) -> Any,
    private val load: suspend (cursor: C?) -> AppResult<PageResult<T, C>>,
) {
    private val mutableState = MutableStateFlow(PagedList.initial<T>())
    public val state: StateFlow<PagedList<T>> = mutableState.asStateFlow()

    private var cursor: C? = null
    private var keys = HashSet<Any>()
    private var job: Job? = null
    private var generation = 0

    public fun loadNext() {
        if (!state.value.canLoadMore) return
        start()
    }

    /** Repeats the failed load with the same cursor. */
    public fun retry() {
        val current = state.value
        if (current.error == null || current.isLoading) return
        start()
    }

    public fun refresh() {
        job?.cancel()
        job = null
        generation++
        cursor = null
        keys = HashSet()
        mutableState.value = PagedList.initial()
        start()
    }

    private fun start() {
        mutableState.update { it.copy(isLoading = true, error = null) }
        val requested = cursor
        val generationKeys = keys
        val started = generation
        job = scope.launch {
            val result = try {
                load(requested)
            } catch (e: CancellationException) {
                // Never stored as an error; a load superseded by refresh() leaves the state to the new load.
                if (started == generation) mutableState.update { it.copy(isLoading = false) }
                throw e
            }
            if (started != generation) return@launch
            when (result) {
                is AppResult.Success -> {
                    val page = result.value
                    val fresh = page.items.filter { generationKeys.add(key(it)) }
                    cursor = page.next
                    mutableState.update {
                        PagedList(it.items + fresh, isLoading = false, error = null, endReached = page.next == null)
                    }
                }
                is AppResult.Failure -> mutableState.update { it.copy(isLoading = false, error = result.error) }
            }
        }
    }
}
