package tv.telvy.feature.playlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.map
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.Video
import tv.telvy.core.ui.LoadState
import tv.telvy.core.ui.PageResult
import tv.telvy.core.ui.PagedList
import tv.telvy.core.ui.Pager
import tv.telvy.core.ui.component.ChannelLookup
import tv.telvy.core.ui.component.ChannelMenuHost
import tv.telvy.core.ui.component.ChannelTarget
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.YouTubeSource

public data class PlaylistHeader(val playlist: Playlist, val description: String?)

public data class PlaylistUiState(
    val header: LoadState<PlaylistHeader>,
    val items: PagedList<Video>,
    /** "Go to channel" of the open card menu (video-card-menu §3.3); its toString() is the state name only. */
    val channelTarget: ChannelTarget? = null,
    /** One-shot: open this channel now; consumed with [PlaylistViewModel.channelOpened]. */
    val channelToOpen: ChannelId? = null,
) {
    /** Counts and state names only: no titles or IDs (video-card-menu AC-19). */
    override fun toString(): String =
        "PlaylistUiState(header=${header::class.simpleName}, items=${items.items.size}, " +
            "loading=${items.isLoading}, channelTarget=$channelTarget, channelToOpen=${channelToOpen != null})"
}

/**
 * Header and first page from `playlist(id)`, then `playlistItems` until `next == null` (features-public §3.8, AC-45).
 */
public class PlaylistViewModel(
    /** Also the container key of the entries' card menus. */
    internal val playlistId: PlaylistId,
    private val source: YouTubeSource,
) : ViewModel(), ChannelMenuHost {
    private val mutableState = MutableStateFlow(PlaylistUiState(LoadState.Loading, PagedList.initial()))
    public val state: StateFlow<PlaylistUiState> = mutableState.asStateFlow()

    private val pager = Pager<Video, PageToken>(viewModelScope, key = { it.id.value }) { cursor ->
        if (cursor == null) loadFirstPage() else loadItems(cursor)
    }

    /** "Go to channel" of the open card menu (video-card-menu §3.2). */
    private val channels = ChannelLookup(viewModelScope, { id -> source.videoDetails(id).map { it.video } })

    init {
        viewModelScope.launch { pager.state.collect { value -> mutableState.update { it.copy(items = value) } } }
        viewModelScope.launch {
            channels.target.collect { target -> mutableState.update { it.copy(channelTarget = target) } }
        }
        viewModelScope.launch {
            channels.toOpen.collect { channel -> mutableState.update { it.copy(channelToOpen = channel) } }
        }
        pager.loadNext()
    }

    public fun loadMore() {
        pager.loadNext()
    }

    /** Repeats the failed load: the header request if it failed, otherwise the failed page. */
    public fun retry() {
        if (state.value.header is LoadState.Failed) setHeader(LoadState.Loading)
        pager.retry()
    }

    override fun prepareChannel(video: Video): Unit = channels.prepare(video)

    override fun openChannel(video: Video): Unit = channels.open(video)

    override fun closeChannel(): Unit = channels.close()

    override fun channelOpened(): Unit = channels.opened()

    private suspend fun loadFirstPage(): AppResult<PageResult<Video, PageToken>> =
        when (val result = source.playlist(playlistId)) {
            is AppResult.Success -> {
                val page = result.value
                setHeader(LoadState.Loaded(PlaylistHeader(page.playlist, page.description)))
                AppResult.Success(PageResult(page.items.items, page.items.next))
            }
            is AppResult.Failure -> {
                setHeader(LoadState.Failed(result.error))
                result
            }
        }

    private suspend fun loadItems(cursor: PageToken): AppResult<PageResult<Video, PageToken>> =
        when (val result = source.playlistItems(playlistId, cursor)) {
            is AppResult.Success -> AppResult.Success(PageResult(result.value.items, result.value.next))
            is AppResult.Failure -> result
        }

    private fun setHeader(header: LoadState<PlaylistHeader>) {
        mutableState.update { it.copy(header = header) }
    }
}
