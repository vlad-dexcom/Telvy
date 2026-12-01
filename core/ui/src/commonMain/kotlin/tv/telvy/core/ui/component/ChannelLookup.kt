package tv.telvy.core.ui.component

import androidx.compose.runtime.Composable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.item_menu_go_to_channel
import tv.telvy.core.resources.item_menu_opening_channel
import tv.telvy.core.ui.TelvyIcon
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** State of "Go to channel" for the open menu (never logged; toString() prints only the state name). */
public sealed interface ChannelTarget {
    public val video: VideoId

    /** [opening]: the user selected the entry; open as soon as the ID is known. */
    public data class Resolving(override val video: VideoId, val opening: Boolean) : ChannelTarget {
        override fun toString(): String = "Resolving(opening=$opening)"
    }

    public data class Resolved(override val video: VideoId, val channel: ChannelId) : ChannelTarget {
        override fun toString(): String = "Resolved"
    }

    public data class Failed(override val video: VideoId, val error: AppError) : ChannelTarget {
        override fun toString(): String = "Failed(${error::class.simpleName})"
    }
}

/** A lookup that does not finish within this time fails with [AppError.Network] (video-card-menu §3.2 rule 5). */
public val ChannelLookupTimeout: Duration = 15.seconds

/**
 * "Go to channel" of an item menu (video-card-menu §3.2). Owned by a view model ([scope] = viewModelScope).
 * [details] returns the video as the public source sees it (callers pass
 * `{ source.videoDetails(it).map { d -> d.video } }`); it is called only for a video without a channel ID whose menu
 * is open, one call at a time, at most [timeout] long. Results are cached in memory (video ID → channel ID, LRU,
 * [CacheSize] entries). Main-thread only (like the view model's state).
 */
public class ChannelLookup(
    private val scope: CoroutineScope,
    private val details: suspend (VideoId) -> AppResult<Video>,
    private val timeout: Duration = ChannelLookupTimeout,
) {
    private val mutableTarget = MutableStateFlow<ChannelTarget?>(null)
    private val mutableToOpen = MutableStateFlow<ChannelId?>(null)

    /** Insertion order = recency (the first entry is the least recently used). */
    private val cache = LinkedHashMap<VideoId, ChannelId>()
    private var job: Job? = null

    /** The running lookup's token: a result counts only while its token is current (§3.2 rule 6). */
    private var running: Any? = null

    /** Non-null while a menu of an ID-less card is open. */
    public val target: StateFlow<ChannelTarget?> = mutableTarget.asStateFlow()

    /** One-shot: open this channel now (the menu closes first). Cleared by [opened]. */
    public val toOpen: StateFlow<ChannelId?> = mutableToOpen.asStateFlow()

    /** The menu of [video] opened: start a lookup if its channel ID is missing and not cached. */
    public fun prepare(video: Video) {
        if (video.channel.id != null) {
            cancel()
            mutableTarget.value = null
            return
        }
        val cached = cached(video.id)
        val current = mutableTarget.value
        when {
            cached != null -> {
                cancel()
                mutableTarget.value = ChannelTarget.Resolved(video.id, cached)
            }
            current?.video == video.id -> Unit
            else -> start(video.id, opening = false)
        }
    }

    /** "Go to channel" selected: open now, or once resolved; after a failure, retry. */
    public fun open(video: Video) {
        val known = video.channel.id
        if (known != null) {
            cancel()
            mutableTarget.value = null
            mutableToOpen.value = known
            return
        }
        val cached = cached(video.id)
        val current = mutableTarget.value
        when {
            cached != null -> {
                cancel()
                mutableTarget.value = ChannelTarget.Resolved(video.id, cached)
                mutableToOpen.value = cached
            }
            current is ChannelTarget.Resolving && current.video == video.id ->
                mutableTarget.value = current.copy(opening = true)
            else -> start(video.id, opening = true)
        }
    }

    /** The menu closed (Back, another entry, row change): cancel the lookup, forget the state. */
    public fun close() {
        cancel()
        mutableTarget.value = null
    }

    /** The UI navigated to [toOpen]. */
    public fun opened() {
        mutableToOpen.value = null
    }

    /** Identity switch (Home, Library): [close] and clear the cache. */
    public fun reset() {
        close()
        mutableToOpen.value = null
        cache.clear()
    }

    private fun cancel() {
        running = null
        job?.cancel()
        job = null
    }

    private fun cached(video: VideoId): ChannelId? {
        val channel = cache.remove(video) ?: return null
        cache[video] = channel
        return channel
    }

    private fun remember(video: VideoId, channel: ChannelId) {
        cache.remove(video)
        cache[video] = channel
        while (cache.size > CacheSize) cache.remove(cache.keys.first())
    }

    private fun start(video: VideoId, opening: Boolean) {
        cancel()
        mutableTarget.value = ChannelTarget.Resolving(video, opening)
        val token = Any()
        running = token
        // viewModelScope runs on Main.immediate: the block may finish before launch returns.
        job = scope.launch {
            val outcome = lookup(video)
            // A late result (closed, or another menu opened meanwhile) changes nothing.
            if (running !== token || mutableTarget.value?.video != video) return@launch
            running = null
            val wasOpening = (mutableTarget.value as? ChannelTarget.Resolving)?.opening == true
            mutableTarget.value = outcome
            if (outcome is ChannelTarget.Resolved) {
                remember(video, outcome.channel)
                if (wasOpening) mutableToOpen.value = outcome.channel
            } else if (outcome is ChannelTarget.Failed) {
                Log.w(TAG) { "Channel lookup failed: ${outcome.error::class.simpleName}" }
            }
        }.takeIf { running === token }
    }

    /** One `details` call, validated (§3.2 rule 3); failures carry generic messages only (never upstream text). */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun lookup(video: VideoId): ChannelTarget {
        val result = try {
            withTimeoutOrNull(timeout) { details(video) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppResult.Failure(AppError.Unknown(e::class.simpleName.orEmpty()))
        } ?: return ChannelTarget.Failed(video, AppError.Network(TimedOut))
        return when (result) {
            is AppResult.Failure -> ChannelTarget.Failed(video, result.error.generic())
            is AppResult.Success -> {
                val channel = result.value.channel.id
                if (result.value.id == video && channel != null) {
                    ChannelTarget.Resolved(video, channel)
                } else {
                    ChannelTarget.Failed(video, AppError.Parsing(NoChannel))
                }
            }
        }
    }

    public companion object {
        /** At most this many looked-up channel IDs are kept (in memory, per [ChannelLookup]). */
        public const val CacheSize: Int = 64

        private const val TAG = "ChannelLookup"
        private const val TimedOut = "Channel lookup timed out"
        private const val NoChannel = "Channel lookup returned no channel"
        private const val FailedMessage = "Channel lookup failed"

        /** The same error type with a fixed message: upstream messages may contain the video ID (§5 3.8). */
        private fun AppError.generic(): AppError = when (this) {
            is AppError.Network -> AppError.Network(FailedMessage)
            is AppError.Http -> AppError.Http(status, FailedMessage)
            is AppError.Security -> AppError.Security(FailedMessage)
            is AppError.Storage -> AppError.Storage(FailedMessage)
            is AppError.Unknown -> AppError.Unknown(FailedMessage)
            is AppError.Unavailable -> AppError.Unavailable(reason, FailedMessage)
            is AppError.Parsing -> AppError.Parsing(FailedMessage)
            is AppError.AuthRequired -> AppError.AuthRequired(reason, FailedMessage)
        }
    }
}

/**
 * The "Go to channel" entry for [video] in [target]'s state (video-card-menu §3.2): icon `AccountBox`, keeps the menu
 * open (the screen closes it when it navigates), `busy` with the label "Opening channel…" while a selected lookup runs.
 */
@Composable
public fun goToChannelAction(video: Video, target: ChannelTarget?, onOpen: () -> Unit): ItemMenuAction {
    val busy = target is ChannelTarget.Resolving && target.video == video.id && target.opening
    val label = stringResource(if (busy) Res.string.item_menu_opening_channel else Res.string.item_menu_go_to_channel)
    return ItemMenuAction(
        label = label,
        icon = TelvyIcon.AccountBox,
        busy = busy,
        keepsMenuOpen = true,
        onClick = onOpen,
    )
}
