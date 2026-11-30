package tv.telvy.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import org.jetbrains.compose.resources.getString
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.map
import tv.telvy.core.model.Video
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.home_fallback_query_gaming
import tv.telvy.core.resources.home_fallback_query_movies
import tv.telvy.core.resources.home_fallback_query_music
import tv.telvy.core.resources.home_fallback_query_podcasts
import tv.telvy.core.ui.PageResult
import tv.telvy.core.ui.PagedList
import tv.telvy.core.ui.Pager
import tv.telvy.core.ui.isRetryable
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.SearchFilter
import tv.telvy.data.youtube.api.TrendingCategory
import tv.telvy.data.youtube.api.YouTubeSource

public data class HomeSection(val category: TrendingCategory, val items: PagedList<Video>)

/** Visible sections in [HomeViewModel.DefaultCategories] order; hidden categories (empty or broken) are left out. */
public data class HomeUiState(val sections: List<HomeSection>)

public class HomeViewModel(
    private val source: YouTubeSource,
    categories: List<TrendingCategory> = DefaultCategories,
    /** Search query used when a category's chart is unusable (AC-14b); null = no fallback. Default: resources. */
    private val fallbackQuery: suspend (TrendingCategory) -> String? = ::localizedFallbackQuery,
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

        /** Query of the search that replaces the chart on later pages; null while the chart itself is shown. */
        private var fallback: String? = null

        private suspend fun load(cursor: PageToken?): AppResult<PageResult<Video, PageToken>> {
            val query = if (cursor == null) null else fallback
            val result = if (query != null) search(query, cursor) else firstOrChartPage(cursor)
            return result.map { PageResult(it.items, it.next) }
        }

        private suspend fun firstOrChartPage(cursor: PageToken?): AppResult<Page<Video>> {
            if (cursor == null) fallback = null
            val chart = source.trending(category, cursor)
            if (chart is AppResult.Failure) Log.w(Tag) { "trending failed: ${chart.error::class.simpleName}" }
            if (cursor != null || !chart.hidesSection()) return chart
            // A chart that YouTube no longer fills or that the extractor cannot parse (NewPipe v0.27.1,
            // youtube-newpipe §8.4) is replaced by a fixed search (AC-14b); if that does not help either, the
            // category is hidden rather than shown as an empty or permanently failing row (AC-14a).
            val query = fallbackQuery(category)?.takeIf { it.isNotBlank() }
            val result = if (query == null) chart else search(query, null).also { fallback = query }
            if (result.hidesSection()) hidden.update { it + category }
            return result
        }

        private suspend fun search(query: String, cursor: PageToken?): AppResult<Page<Video>> {
            val result = source.search(query, SearchFilter.Videos, cursor)
            if (result is AppResult.Failure) Log.w(Tag) { "fallback search failed: ${result.error::class.simpleName}" }
            return result.map { found ->
                Page(found.items.filterIsInstance<ContentItem.VideoItem>().map { it.video }, found.next)
            }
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

/** Default fallback queries (features-public §3.4, AC-14b): localized; Live has none. */
internal suspend fun localizedFallbackQuery(category: TrendingCategory): String? {
    val resource = when (category) {
        TrendingCategory.Live -> return null
        TrendingCategory.Music -> Res.string.home_fallback_query_music
        TrendingCategory.Gaming -> Res.string.home_fallback_query_gaming
        TrendingCategory.MoviesAndTrailers -> Res.string.home_fallback_query_movies
        TrendingCategory.Podcasts -> Res.string.home_fallback_query_podcasts
    }
    // Home must not crash because a resource cannot be read; the category is then just hidden (AC-14a).
    return try {
        getString(resource)
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        Log.w("Home") { "fallback query unavailable: ${e::class.simpleName}" }
        null
    }
}
