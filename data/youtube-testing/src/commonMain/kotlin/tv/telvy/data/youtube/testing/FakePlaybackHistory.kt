package tv.telvy.data.youtube.testing

import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.PlaybackHistory
import tv.telvy.data.youtube.api.PlaybackRecording
import tv.telvy.data.youtube.api.PlaybackSubject
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.update
import kotlin.time.Duration

/** A call recorded by [FakePlaybackHistory]. */
public sealed interface PlaybackEvent {
    public data class Started(val subject: PlaybackSubject) : PlaybackEvent

    public data class Progress(val position: Duration, val isPlaying: Boolean) : PlaybackEvent

    public data class Seek(val from: Duration, val to: Duration) : PlaybackEvent

    public data class Finish(val position: Duration) : PlaybackEvent
}

/**
 * In-memory [PlaybackHistory] for player tests (spec library §3.1). [resumePosition] answers from [resume]; every
 * recording appends to [events]. Like the real implementation, calls after `finish` are ignored.
 */
@OptIn(ExperimentalAtomicApi::class)
public class FakePlaybackHistory(public var resume: Map<VideoId, Duration> = emptyMap()) : PlaybackHistory {
    private val recorded = AtomicReference(emptyList<PlaybackEvent>())
    private val lookups = AtomicReference(emptyList<VideoId>())

    public val events: List<PlaybackEvent> get() = recorded.load()

    /** Videos passed to [resumePosition], in call order. */
    public val resumeLookups: List<VideoId> get() = lookups.load()

    override suspend fun resumePosition(video: VideoId, duration: Duration?): Duration? {
        lookups.update { it + video }
        return resume[video]
    }

    override fun startRecording(subject: PlaybackSubject): PlaybackRecording {
        add(PlaybackEvent.Started(subject))
        return object : PlaybackRecording {
            private var finished = false

            override fun onProgress(position: Duration, isPlaying: Boolean) {
                if (!finished) add(PlaybackEvent.Progress(position, isPlaying))
            }

            override fun onSeek(from: Duration, to: Duration) {
                if (!finished) add(PlaybackEvent.Seek(from, to))
            }

            override fun finish(position: Duration) {
                if (finished) return
                finished = true
                add(PlaybackEvent.Finish(position))
            }
        }
    }

    private fun add(event: PlaybackEvent) {
        recorded.update { it + event }
    }
}
