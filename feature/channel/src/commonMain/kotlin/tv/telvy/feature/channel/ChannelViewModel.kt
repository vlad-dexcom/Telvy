package tv.telvy.feature.channel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.ChannelId
import tv.telvy.core.ui.LoadState
import tv.telvy.core.ui.PageResult
import tv.telvy.core.ui.PagedList
import tv.telvy.core.ui.Pager
import tv.telvy.data.youtube.api.ChannelDetails
import tv.telvy.data.youtube.api.ChannelTab
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.YouTubeSource

public data class ChannelUiState(
    val header: LoadState<ChannelDetails>,
    /** The first of `details.tabs` once loaded; null while loading or when the channel has no tabs. */
    val selectedTab: ChannelTab?,
    /** Loaded lazily on first selection. */
    val tabs: Map<ChannelTab, PagedList<ContentItem>>,
)

/** Channel header plus one independent [Pager] per tab (features-public §3.8, AC-43). */
public class ChannelViewModel(
    private val channelId: ChannelId,
    private val source: YouTubeSource,
) : ViewModel() {
    private val mutableState =
        MutableStateFlow(ChannelUiState(LoadState.Loading, selectedTab = null, tabs = emptyMap()))
    public val state: StateFlow<ChannelUiState> = mutableState.asStateFlow()

    private val pagers = mutableMapOf<ChannelTab, Pager<ContentItem, PageToken>>()
    private var headerJob: Job? = null

    init {
        loadHeader()
    }

    /** Selects [tab] (ignored if the channel does not have it) and loads its first page on the first selection. */
    public fun selectTab(tab: ChannelTab) {
        val details = (state.value.header as? LoadState.Loaded)?.value ?: return
        if (tab !in details.tabs) return
        mutableState.update { it.copy(selectedTab = tab) }
        if (tab !in pagers) {
            pagers[tab] = createPager(tab)
            pagers.getValue(tab).loadNext()
        }
    }

    /** Next page of the selected tab. */
    public fun loadMore() {
        state.value.selectedTab?.let { pagers[it]?.loadNext() }
    }

    /** Reloads a failed header, otherwise repeats the failed load of the selected tab. */
    public fun retry() {
        if (state.value.header is LoadState.Failed) {
            loadHeader()
        } else {
            state.value.selectedTab?.let { pagers[it]?.retry() }
        }
    }

    private fun loadHeader() {
        if (headerJob?.isActive == true) return
        mutableState.update { it.copy(header = LoadState.Loading) }
        headerJob = viewModelScope.launch {
            when (val result = source.channel(channelId)) {
                is AppResult.Success -> {
                    mutableState.update { it.copy(header = LoadState.Loaded(result.value)) }
                    result.value.tabs.firstOrNull()?.let(::selectTab)
                }
                is AppResult.Failure -> mutableState.update { it.copy(header = LoadState.Failed(result.error)) }
            }
        }
    }

    private fun createPager(tab: ChannelTab): Pager<ContentItem, PageToken> {
        val pager = Pager<ContentItem, PageToken>(viewModelScope, key = ContentItem::key) { cursor ->
            when (val result = source.channelTab(channelId, tab, cursor)) {
                is AppResult.Success -> AppResult.Success(PageResult(result.value.items, result.value.next))
                is AppResult.Failure -> result
            }
        }
        viewModelScope.launch {
            pager.state.collect { paged -> mutableState.update { it.copy(tabs = it.tabs + (tab to paged)) } }
        }
        return pager
    }
}

/** Stable identity of a content item across pages (de-duplication and lazy keys). */
internal fun ContentItem.key(): String = when (this) {
    is ContentItem.VideoItem -> "v:${video.id.value}"
    is ContentItem.ChannelItem -> "c:${channel.id.value}"
    is ContentItem.PlaylistItem -> "p:${playlist.id.value}"
}
