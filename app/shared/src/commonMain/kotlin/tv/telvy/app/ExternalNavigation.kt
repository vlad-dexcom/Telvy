package tv.telvy.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tv.telvy.core.model.VideoId

/**
 * App-scoped, in-memory hand-off of a video selected in Android TV system search (voice-search §3.5): posted by
 * `ExternalSearchActivity`, turned into `VideoRoute` (details, never the player) by [TelvyApp] on every device type.
 * Single slot: a newer video replaces an unconsumed one. Nothing is persisted.
 */
public class ExternalNavigation {
    private val slot = MutableStateFlow<VideoId?>(null)

    public val pending: StateFlow<VideoId?> = slot.asStateFlow()

    public fun post(videoId: VideoId) {
        slot.value = videoId
    }

    /** Compare-and-clear: a newer post is kept. */
    public fun consume(videoId: VideoId) {
        slot.compareAndSet(videoId, null)
    }
}
