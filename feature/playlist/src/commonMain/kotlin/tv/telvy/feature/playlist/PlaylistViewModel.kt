package tv.telvy.feature.playlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.Video
import tv.telvy.core.ui.LoadState
import tv.telvy.core.ui.PageResult
import tv.telvy.core.ui.PagedList
import tv.telvy.core.ui.Pager
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.YouTubeSource

public data class PlaylistHeader(val playlist: Playlist, val description: String?)

public data class PlaylistUiState(
    val header: LoadState<PlaylistHeader>,
    val items: PagedList<Video>,
)

/**
 * Header and first page from `playlist(id)`, then `playlistItems` until `next == null` (features-public §3.8, AC-45).
 */
public class PlaylistViewModel(
    private val playlistId: PlaylistId,
    private val source: YouTubeSource,
) : ViewModel() {
    private val mutableState = MutableStateFlow(PlaylistUiState(LoadState.Loading, PagedList.initial()))
    public val state: StateFlow<PlaylistUiState> = mutableState.asStateFlow()

    private val pager = Pager<Video, PageToken>(viewModelScope, key = { it.id.value }) { cursor ->
        if (cursor == null) loadFirstPage() else loadItems(cursor)
    }

    init {
        viewModelScope.launch { pager.state.collect { value -> mutableState.update { it.copy(items = value) } } }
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
