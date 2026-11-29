package tv.telvy.feature.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.map
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.Settings
import tv.telvy.core.ui.PageResult
import tv.telvy.core.ui.PagedList
import tv.telvy.core.ui.Pager
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.SearchFilter
import tv.telvy.data.youtube.api.YouTubeSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** "Showing results for" ([isCorrected]) vs "Did you mean". */
public data class SearchCorrection(val text: String, val isCorrected: Boolean)

public data class SearchUiState(
    val query: String,
    val filter: SearchFilter,
    /** Empty when disabled, failed, or query blank. */
    val suggestions: List<String>,
    /** Filtered by the query prefix (case-insensitive). */
    val history: List<String>,
    val submittedQuery: String?,
    /** Null before the first submit. */
    val results: PagedList<ContentItem>?,
    val correction: SearchCorrection?,
) {
    // The typed text is private: it never ends up in logs through toString() (§3.5, AC-22).
    override fun toString(): String =
        "SearchUiState(filter=$filter, suggestions=${suggestions.size}, history=${history.size}, " +
            "submitted=${submittedQuery != null}, results=$results, correction=${correction != null})"
}

@Suppress("TooManyFunctions") // The §3.5 API.
public class SearchViewModel(
    private val source: YouTubeSource,
    private val history: SearchHistoryRepository,
    private val settings: Settings,
) : ViewModel() {
    private val mutableState = MutableStateFlow(
        SearchUiState(
            query = "",
            filter = SearchFilter.All,
            suggestions = emptyList(),
            history = emptyList(),
            submittedQuery = null,
            results = null,
            correction = null,
        ),
    )
    public val state: StateFlow<SearchUiState> = mutableState.asStateFlow()

    private var allHistory = emptyList<String>()
    private var suggestionsJob: Job? = null
    private var searchScope: CoroutineScope? = null
    private var pager: Pager<ContentItem, PageToken>? = null

    init {
        viewModelScope.launch {
            history.observe().collect { entries ->
                allHistory = entries
                mutableState.update { it.copy(history = entries.matching(it.query)) }
            }
        }
    }

    public fun onQueryChange(query: String) {
        mutableState.update { it.copy(query = query, history = allHistory.matching(query)) }
        requestSuggestions(normalizeQuery(query))
    }

    public fun submit(query: String = state.value.query) {
        val normalized = normalizeQuery(query)
        if (normalized.isEmpty()) return
        suggestionsJob?.cancel()
        mutableState.update {
            it.copy(
                query = normalized,
                suggestions = emptyList(),
                history = allHistory.matching(normalized),
                submittedQuery = normalized,
            )
        }
        viewModelScope.launch {
            if (settings.get(AppSettings.SearchHistoryEnabled)) history.add(normalized)
        }
        search(normalized, state.value.filter)
    }

    /** Re-runs the submitted query. */
    public fun setFilter(filter: SearchFilter) {
        if (filter == state.value.filter) return
        mutableState.update { it.copy(filter = filter) }
        state.value.submittedQuery?.let { search(it, filter) }
    }

    public fun loadMore() {
        pager?.loadNext()
    }

    public fun retry() {
        pager?.retry()
    }

    public fun removeFromHistory(query: String) {
        viewModelScope.launch { history.remove(query) }
    }

    public fun clearHistory() {
        viewModelScope.launch { history.clear() }
    }

    private fun requestSuggestions(query: String) {
        suggestionsJob?.cancel()
        if (query.isEmpty()) {
            mutableState.update { it.copy(suggestions = emptyList()) }
            return
        }
        suggestionsJob = viewModelScope.launch {
            delay(SuggestionDebounce)
            val suggestions = if (settings.get(AppSettings.SearchSuggestionsEnabled)) {
                when (val result = source.searchSuggestions(query)) {
                    is AppResult.Success -> result.value
                    is AppResult.Failure -> emptyList<String>().also { logFailure("suggestions", result.error) }
                }
            } else {
                emptyList()
            }
            mutableState.update { it.copy(suggestions = suggestions) }
        }
    }

    private fun search(query: String, filter: SearchFilter) {
        searchScope?.cancel()
        val scope = CoroutineScope(viewModelScope.coroutineContext + Job(viewModelScope.coroutineContext[Job]))
        val newPager = Pager<ContentItem, PageToken>(scope, key = ::itemKey) { cursor ->
            val result = source.search(query, filter, cursor)
            when (result) {
                is AppResult.Failure -> logFailure("search", result.error)
                is AppResult.Success -> if (cursor == null) {
                    val correction = result.value.suggestion?.let { SearchCorrection(it, result.value.isCorrected) }
                    mutableState.update { it.copy(correction = correction) }
                }
            }
            result.map { PageResult(it.items, it.next) }
        }
        searchScope = scope
        pager = newPager
        mutableState.update { it.copy(results = PagedList.initial(), correction = null) }
        scope.launch { newPager.state.collect { results -> mutableState.update { it.copy(results = results) } } }
        newPager.loadNext()
    }

    public companion object {
        public val SuggestionDebounce: Duration = 300.milliseconds
        public const val MAX_QUERY_LENGTH: Int = 200
        private const val Tag = "Search"

        // Error type only: the query, the error message and the cause may all contain the search text (§3.5).
        private fun logFailure(what: String, error: AppError) {
            Log.w(Tag) { "$what failed: ${error::class.simpleName}" }
        }
    }
}

private val Whitespace = Regex("\\s+")

/** Trimmed, whitespace collapsed, truncated to [SearchViewModel.MAX_QUERY_LENGTH]; "" for a blank query. */
internal fun normalizeQuery(raw: String): String =
    raw.trim().replace(Whitespace, " ").take(SearchViewModel.MAX_QUERY_LENGTH).trimEnd()

private fun List<String>.matching(query: String): List<String> {
    val prefix = normalizeQuery(query)
    return if (prefix.isEmpty()) this else filter { it.startsWith(prefix, ignoreCase = true) }
}

internal fun itemKey(item: ContentItem): String = when (item) {
    is ContentItem.VideoItem -> "video:${item.video.id.value}"
    is ContentItem.ChannelItem -> "channel:${item.channel.id.value}"
    is ContentItem.PlaylistItem -> "playlist:${item.playlist.id.value}"
}
