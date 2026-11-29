package tv.telvy.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.map
import tv.telvy.core.model.Video
import tv.telvy.core.ui.PageResult
import tv.telvy.core.ui.PagedList
import tv.telvy.core.ui.Pager
import tv.telvy.core.ui.isRetryable
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.TrendingCategory
import tv.telvy.data.youtube.api.YouTubeSource

public data class HomeSection(val category: TrendingCategory, val items: PagedList<Video>)

/** Visible sections in [HomeViewModel.DefaultCategories] order; hidden categories (empty or broken) are left out. */
public data class HomeUiState(val sections: List<HomeSection>)

public class HomeViewModel(
    private val source: YouTubeSource,
    categories: List<TrendingCategory> = DefaultCategories,
) : ViewModel() {
    private val hidden = MutableStateFlow(emptySet<TrendingCategory>())
    private val sections = categories.distinct().map { Section(it) }

    public val state: StateFlow<HomeUiState> = combine(sections.map { it.pager.state }) { states -> states.toList() }
        .combine(hidden) { states, hiddenCategories -> uiState(states, hiddenCategories) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, uiState(sections.map { it.pager.state.value }, emptySet()))

    init {
        sections.filter { it.category in EagerCategories }.forEach { it.loadNext() }
    }

    /** Called when a section becomes visible; first call loads page 1, later calls load the next page. */
    public fun loadMore(category: TrendingCategory) {
        if (category in hidden.value) return
        section(category)?.loadNext()
    }

    public fun retry(category: TrendingCategory) {
        section(category)?.pager?.retry()
    }

    /** Reloads every section that was loaded at least once, including the ones hidden as empty or broken. */
    public fun refresh() {
        val loaded = sections.filter { it.started }
        hidden.update { it - loaded.map(Section::category).toSet() }
        loaded.forEach { it.pager.refresh() }
    }

    private fun section(category: TrendingCategory): Section? = sections.firstOrNull { it.category == category }

    private fun uiState(states: List<PagedList<Video>>, hiddenCategories: Set<TrendingCategory>) = HomeUiState(
        sections.zip(states)
            .filter { (section, _) -> section.category !in hiddenCategories }
            .map { (section, items) -> HomeSection(section.category, items) },
    )

    private inner class Section(val category: TrendingCategory) {
        var started = false
            private set

        val pager = Pager<Video, PageToken>(viewModelScope, key = { it.id }) { cursor -> load(cursor) }

        fun loadNext() {
            started = true
            pager.loadNext()
        }

        private suspend fun load(cursor: PageToken?): AppResult<PageResult<Video, PageToken>> {
            val result = source.trending(category, cursor)
            if (result is AppResult.Failure) Log.w(Tag) { "trending failed: ${result.error::class.simpleName}" }
            // A chart that YouTube no longer fills or that the extractor cannot parse is hidden, not shown as an
            // empty or permanently failing row (NewPipe v0.27.1, youtube-newpipe §8.4). Transient errors keep the
            // row with an inline Retry.
            if (cursor == null && result.hidesSection()) hidden.update { it + category }
            return result.map { PageResult(it.items, it.next) }
        }
    }

    public companion object {
        /**
         * Live and Music first (youtube-newpipe §7 decision 8), then Gaming, MoviesAndTrailers, Podcasts
         * (§7 decision 2).
         */
        public val DefaultCategories: List<TrendingCategory> = listOf(
            TrendingCategory.Live,
            TrendingCategory.Music,
            TrendingCategory.Gaming,
            TrendingCategory.MoviesAndTrailers,
            TrendingCategory.Podcasts,
        )

        private val EagerCategories = setOf(TrendingCategory.Live, TrendingCategory.Music)
        private const val Tag = "Home"
    }
}

/** First page with no videos, or a failure that retrying cannot fix (unparsable response, unavailable content). */
private fun AppResult<Page<Video>>.hidesSection(): Boolean = when (this) {
    is AppResult.Success -> value.items.isEmpty()
    is AppResult.Failure -> error is AppError.Parsing || !error.isRetryable
}
