package tv.telvy.feature.video

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.VideoId
import tv.telvy.data.thirdparty.api.DislikeSource
import tv.telvy.data.thirdparty.api.VideoVotes
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.VideoDetails
import tv.telvy.data.youtube.api.YouTubeSource

public sealed interface VideoUiState {
    public data object Loading : VideoUiState

    public data class Error(val error: AppError) : VideoUiState

    public data class Content(
        val details: VideoDetails,
        val related: List<ContentItem>,
        /** Details are still shown if only related failed. */
        val relatedError: AppError?,
        val descriptionExpanded: Boolean,
        /** Return YouTube Dislike estimate (third-party §3.6.2): null until loaded, and on failure. */
        val votes: VideoVotes? = null,
    ) : VideoUiState
}

/**
 * Video details (features-public §3.6): `videoDetails` and `related` run concurrently. [dislikes] (third-party
 * §3.6.2) runs concurrently too, but its result never delays or replaces the details.
 */
public class VideoViewModel(
    private val videoId: VideoId,
    private val source: YouTubeSource,
    private val dislikes: DislikeSource = DislikeSource.None,
) : ViewModel() {
    private val mutableState = MutableStateFlow<VideoUiState>(VideoUiState.Loading)
    public val state: StateFlow<VideoUiState> = mutableState.asStateFlow()

    private var job: Job? = null
    private var votes: VideoVotes? = null

    init {
        viewModelScope.launch { loadVotes() }
        load()
    }

    public fun retry() {
        load()
    }

    public fun retryRelated() {
        val content = mutableState.value as? VideoUiState.Content ?: return
        if (content.relatedError == null) return
        mutableState.value = content.copy(relatedError = null)
        job?.cancel()
        job = viewModelScope.launch {
            val related = source.related(videoId)
            mutableState.update { current ->
                if (current !is VideoUiState.Content) return@update current
                when (related) {
                    is AppResult.Success -> current.copy(related = related.value, relatedError = null)
                    is AppResult.Failure -> current.copy(relatedError = related.error)
                }
            }
        }
    }

    public fun toggleDescription() {
        mutableState.update {
            if (it is VideoUiState.Content) {
                it.copy(
                    descriptionExpanded = !it.descriptionExpanded
                )
            } else {
                it
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // DislikeSource never throws by contract; a broken one must not crash here
    private suspend fun loadVotes() {
        val loaded = try {
            dislikes.votes(videoId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return
        votes = loaded
        mutableState.update { if (it is VideoUiState.Content) it.copy(votes = loaded) else it }
    }

    private fun load() {
        job?.cancel()
        mutableState.value = VideoUiState.Loading
        job = viewModelScope.launch {
            val details = async { source.videoDetails(videoId) }
            val related = async { source.related(videoId) }
            mutableState.value = when (val d = details.await()) {
                is AppResult.Failure -> {
                    related.cancel()
                    VideoUiState.Error(d.error)
                }
                is AppResult.Success -> when (val r = related.await()) {
                    is AppResult.Success -> VideoUiState.Content(d.value, r.value, null, false, votes)
                    is AppResult.Failure -> VideoUiState.Content(d.value, emptyList(), r.error, false, votes)
                }
            }
        }
    }
}
