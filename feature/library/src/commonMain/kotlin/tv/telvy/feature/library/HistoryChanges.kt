package tv.telvy.feature.library

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import tv.telvy.core.model.VideoId

/** One finished recording of [video] by [owner] (continue-watching §3.4). IDs are never printed. */
public data class RecordingFinished(val owner: HistoryOwner, val video: VideoId) {
    override fun toString(): String = "RecordingFinished($owner)"
}

/** In-process signal between DefaultPlaybackHistory and DefaultContinueWatching (one instance, libraryModule). */
public class HistoryChanges {
    private val finished = MutableSharedFlow<RecordingFinished>(
        extraBufferCapacity = BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Emitted after a recording's last local write and, when signed in, after WatchSession.finish returned. */
    public val recordingFinished: SharedFlow<RecordingFinished> = finished.asSharedFlow()

    internal fun emitFinished(event: RecordingFinished) {
        finished.tryEmit(event)
    }

    override fun toString(): String = "HistoryChanges"

    private companion object {
        const val BUFFER = 64
    }
}
