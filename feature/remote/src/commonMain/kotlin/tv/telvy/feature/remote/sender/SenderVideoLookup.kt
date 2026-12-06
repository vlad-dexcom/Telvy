package tv.telvy.feature.remote.sender

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.data.remote.api.sender.RemoteSender
import tv.telvy.data.remote.api.sender.SenderState
import tv.telvy.data.youtube.api.YouTubeSource
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The phone's own title/thumbnail lookup of the video on the TV (remote-sender §3.5): one
 * [YouTubeSource.videoDetails] per new video, at most one per [LookupInterval], cached; [titleResets] (account
 * switches on the phone) clears the cache. PR-S3: one process-wide instance is shared by the remote screen and the
 * background notification, so both show the same title and thumbnail (§3.13). Incoming state only selects which
 * video to look up; nothing here navigates or plays. Logs nothing.
 */
public class SenderVideoLookup(
    private val sender: RemoteSender,
    private val source: YouTubeSource,
    private val clock: Clock,
    private val titleResets: Flow<Unit> = emptyFlow(),
) {
    private val mutableKnown = MutableStateFlow<Map<VideoId, SenderVideo>>(emptyMap())
    private val requests = Channel<VideoId>(Channel.CONFLATED)
    private var lastLookup: Instant? = null

    /** Looked-up videos; an entry with a null title is a failed lookup ("Video on TV"). */
    public val known: StateFlow<Map<VideoId, SenderVideo>> = mutableKnown.asStateFlow()

    /** Videos the phone already knows (cards, player) need no lookup. */
    public fun remember(video: Video) {
        mutableKnown.update {
            it + (video.id to SenderVideo(video.id, video.title, video.channel.name, video.thumbnails))
        }
    }

    /** Runs the lookups until cancelled (the owner's scope: the app's, or a view model's in tests). */
    public suspend fun run(): Unit = coroutineScope {
        launch {
            sender.state.map { (it as? SenderState.Connected)?.playback?.videoId }
                .distinctUntilChanged()
                .filterNotNull()
                .collect { requests.trySend(it) }
        }
        launch {
            titleResets.collect {
                mutableKnown.value = emptyMap()
                (sender.state.value as? SenderState.Connected)?.playback?.videoId?.let { requests.trySend(it) }
            }
        }
        for (id in requests) lookup(id)
    }

    private suspend fun lookup(id: VideoId) {
        if (id in mutableKnown.value) return
        val wait = lastLookup?.let { LookupInterval - (clock.now() - it) }
        if (wait != null && wait > Duration.ZERO) delay(wait)
        if (id in mutableKnown.value) return
        lastLookup = clock.now()
        val found = when (val result = source.videoDetails(id)) {
            is AppResult.Success -> result.value.video.let { SenderVideo(id, it.title, it.channel.name, it.thumbnails) }
            is AppResult.Failure -> SenderVideo(id, null, null, emptyList())
        }
        mutableKnown.update { it + (id to found) }
    }

    public companion object {
        /** At most one title lookup per 2 s (§3.5). */
        public val LookupInterval: Duration = 2.seconds
    }
}
