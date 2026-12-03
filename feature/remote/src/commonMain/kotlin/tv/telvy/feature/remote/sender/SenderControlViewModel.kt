package tv.telvy.feature.remote.sender

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.RemoteSender
import tv.telvy.data.remote.api.sender.SavedScreenId
import tv.telvy.data.remote.api.sender.SenderCommand
import tv.telvy.data.remote.api.sender.SenderQueue
import tv.telvy.data.remote.api.sender.SenderResult
import tv.telvy.data.remote.api.sender.SenderState
import tv.telvy.data.remote.api.sender.TakeBackResult
import tv.telvy.data.remote.api.sender.TvAfterTakeBack
import tv.telvy.data.remote.api.sender.TvPlayState
import tv.telvy.data.remote.api.sender.TvPlayback
import tv.telvy.data.youtube.api.YouTubeSource
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** The connection line of the remote screen (remote-sender §3.7). */
public enum class SenderStatus { Idle, Connecting, WaitingForTv, NoResponse, Connected, Offline, Reconnecting, Lost }

/** What the phone shows about a video on the TV, from its own lookup (§3.5); [title] null = "Video on TV". */
public data class SenderVideo(
    val videoId: VideoId,
    val title: String?,
    val channel: String?,
    val thumbnails: List<Thumbnail>,
)

/** One-shot messages of the sender UI, shown by `:app:shared` as a transient notice. */
public enum class SenderNotice { StopFailed, PauseFailed, AddedToQueue, SendFailed, NothingPlaying }

/** The "Watch on phone" sheet (§3.12): the video the user sees, captured when the sheet opened. */
public data class TakeBackSheet(val video: SenderVideo)

/** What `:app:shared` opens after "Watch on phone": `PlayerRoute(videoId, playlistId, start)` with `replacePlayer`. */
public data class TakeBackOpen(val videoId: VideoId, val playlistId: PlaylistId?, val start: Duration)

/** State of the remote screen and the mini-controller. */
public data class SenderControlUiState(
    val sender: SenderState,
    val status: SenderStatus,
    /** The TV's sanitized name (plain text), null while Idle. */
    val screenName: String?,
    /** The remembered TV, for "Forget" on the Lost state. */
    val savedScreen: SavedScreenId?,
    /** All controls are enabled only while `Active` and the screen is online (§3.7). */
    val controlsEnabled: Boolean,
    val playback: TvPlayback?,
    /** The video the TV reports, with the phone's own title/thumbnail lookup. */
    val nowPlaying: SenderVideo?,
    /** The queue this phone sent; [queueTitles] has the titles the phone knows. */
    val queue: SenderQueue?,
    val queueTitles: Map<VideoId, String>,
    /** The TV's video is not in the phone's queue ("Playing on TV" outside the queue, §3.5). */
    val outsideQueue: Boolean,
    val takeBackSheet: TakeBackSheet?,
) {
    /** "Watch on phone" (§3.12, AC-S48/AC-S50): `Active`, `screenOnline` and a video on the TV. */
    val canWatchOnPhone: Boolean get() = controlsEnabled && playback?.videoId != null

    /** Connected (any approval), reconnecting or lost: the mini-controller and the remote screen have a TV. */
    val hasTv: Boolean get() = status != SenderStatus.Idle

    public companion object {
        public val Idle: SenderControlUiState = SenderControlUiState(
            SenderState.Idle, SenderStatus.Idle, null, null, false, null, null, null, emptyMap(), false, null,
        )
    }
}

/**
 * The TV's position at [now]: the last reported position plus the time since it was reported while `Playing`,
 * clamped to the duration (the progress bar moves locally, §3.7).
 */
public fun TvPlayback.positionAt(now: Instant): Duration {
    val elapsed = if (state == TvPlayState.Playing) (now - positionAt).coerceAtLeast(Duration.ZERO) else Duration.ZERO
    val moved = position + elapsed
    val end = duration
    return if (end != null && end > Duration.ZERO) {
        moved.coerceIn(
            Duration.ZERO,
            end
        )
    } else {
        moved.coerceAtLeast(Duration.ZERO)
    }
}

/**
 * Remote screen, mini-controller and "Watch on phone" (remote-sender §3.7, §3.12). Incoming TV state is
 * display-only: nothing here navigates or plays on its own; only [watchOnPhone] (after the user's tap in the sheet)
 * returns a video to open, and it is the one whose title the sheet showed (AC-S51). Titles come from
 * [YouTubeSource.videoDetails]: one lookup per new video, at most one per [LookupInterval], cached; [titleResets]
 * (account switches on the phone) clears the cache. Logs nothing about videos or the TV.
 */
@Suppress("TooManyFunctions")
public class SenderControlViewModel(
    private val sender: RemoteSender,
    private val source: YouTubeSource,
    public val clock: Clock,
    titleResets: Flow<Unit> = emptyFlow(),
) : ViewModel() {
    private class Lookup(val title: String?, val channel: String?, val thumbnails: List<Thumbnail>)

    private val lookups = MutableStateFlow<Map<VideoId, Lookup>>(emptyMap())
    private val sheet = MutableStateFlow<TakeBackSheet?>(null)
    private val mutableNotice = MutableStateFlow<SenderNotice?>(null)
    private val mutableMenuOpen = MutableStateFlow(false)
    private val requests = Channel<VideoId>(Channel.CONFLATED)
    private var lastLookup: Instant? = null

    /** The mini-controller's overflow menu is open (§3.7, AC-S52). */
    public val menuOpen: StateFlow<Boolean> = mutableMenuOpen.asStateFlow()

    /** The latest one-shot message; [clearNotice] after showing it. */
    public val notice: StateFlow<SenderNotice?> = mutableNotice.asStateFlow()

    public val state: StateFlow<SenderControlUiState> = combine(sender.state, lookups, sheet) { s, known, sheet ->
        uiState(s, known, sheet)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, uiState(sender.state.value, emptyMap(), null))

    init {
        viewModelScope.launch {
            sender.state.map { (it as? SenderState.Connected)?.playback?.videoId }
                .distinctUntilChanged()
                .filterNotNull()
                .collect { requests.trySend(it) }
        }
        viewModelScope.launch { for (id in requests) lookup(id) }
        viewModelScope.launch {
            titleResets.collect {
                lookups.value = emptyMap()
                (sender.state.value as? SenderState.Connected)?.playback?.videoId?.let { requests.trySend(it) }
            }
        }
    }

    private suspend fun lookup(id: VideoId) {
        if (id in lookups.value) return
        val wait = lastLookup?.let { LookupInterval - (clock.now() - it) }
        if (wait != null && wait > Duration.ZERO) delay(wait)
        if (id in lookups.value) return
        lastLookup = clock.now()
        val found = when (val result = source.videoDetails(id)) {
            is AppResult.Success -> result.value.video.let { Lookup(it.title, it.channel.name, it.thumbnails) }
            is AppResult.Failure -> Lookup(null, null, emptyList())
        }
        lookups.update { it + (id to found) }
    }

    /** Videos the phone already knows (cards, player) need no lookup. */
    public fun remember(video: Video) {
        lookups.update { it + (video.id to Lookup(video.title, video.channel.name, video.thumbnails)) }
    }

    @Suppress("CyclomaticComplexMethod") // One branch per SenderState and approval case.
    private fun uiState(s: SenderState, known: Map<VideoId, Lookup>, sheet: TakeBackSheet?): SenderControlUiState {
        val connected = s as? SenderState.Connected
        val playback = connected?.playback
        val nowPlaying = playback?.videoId?.let { id -> known[id].toVideo(id) }
        val queue = connected?.queue
        val (status, name, savedId) = when (s) {
            SenderState.Idle, is SenderState.Unavailable -> Triple(SenderStatus.Idle, null, null)
            is SenderState.Connecting -> Triple(SenderStatus.Connecting, s.screen.name, s.screen.id)
            is SenderState.Connected -> Triple(
                when {
                    !s.screenOnline -> SenderStatus.Offline
                    s.approval == ApprovalState.Active -> SenderStatus.Connected
                    s.approval == ApprovalState.NoResponse -> SenderStatus.NoResponse
                    else -> SenderStatus.WaitingForTv
                },
                s.screen.name,
                s.screen.id,
            )
            is SenderState.Reconnecting -> Triple(SenderStatus.Reconnecting, s.screen.name, s.screen.id)
            is SenderState.Lost -> Triple(SenderStatus.Lost, s.screen.name, s.screen.id)
        }
        val enabled = connected != null && connected.approval == ApprovalState.Active && connected.screenOnline
        return SenderControlUiState(
            sender = s,
            status = status,
            screenName = name,
            savedScreen = savedId,
            controlsEnabled = enabled,
            playback = playback,
            nowPlaying = nowPlaying,
            queue = queue,
            queueTitles = queue?.videoIds.orEmpty().mapNotNull { id -> known[id]?.title?.let { id to it } }.toMap(),
            outsideQueue = playback?.videoId != null && queue != null && playback.videoId !in queue.videoIds,
            takeBackSheet = sheet.takeIf { enabled },
        )
    }

    private fun Lookup?.toVideo(id: VideoId) = SenderVideo(id, this?.title, this?.channel, this?.thumbnails.orEmpty())

    private fun send(command: SenderCommand) {
        if (!state.value.controlsEnabled) return
        viewModelScope.launch { sender.send(command) }
    }

    public fun playPause() {
        send(if (state.value.playback?.state == TvPlayState.Playing) SenderCommand.Pause else SenderCommand.Play)
    }

    /** ±10 s (`SeekBy`, the player's step, §3.7). */
    public fun seekBy(delta: Duration) {
        send(SenderCommand.SeekBy(delta))
    }

    /** The seek bar was released at [position]. */
    public fun seekTo(position: Duration) {
        send(SenderCommand.SeekTo(position.coerceAtLeast(Duration.ZERO)))
    }

    public fun previous() {
        send(SenderCommand.Previous)
    }

    public fun next() {
        send(SenderCommand.Next)
    }

    public fun stop() {
        send(SenderCommand.Stop)
    }

    /** Volume slider (0..100); the sender coalesces drags (§3.5). */
    public fun setVolume(volume: Int) {
        send(SenderCommand.SetVolume(volume.coerceIn(0, MAX_VOLUME), null))
    }

    public fun toggleMute() {
        val playback = state.value.playback ?: return
        send(SenderCommand.SetVolume(playback.volume ?: MAX_VOLUME, muted = playback.muted != true))
    }

    /** A tap on a queue item: `PlayQueue` of the phone's queue at [index] from the start. */
    public fun playQueueItem(index: Int) {
        val queue = state.value.queue ?: return
        if (index !in queue.videoIds.indices) return
        send(SenderCommand.PlayQueue(queue.videoIds, index, queue.playlistId, Duration.ZERO))
    }

    /** Disconnect: back to Idle, the TV stays remembered. */
    public fun disconnect() {
        viewModelScope.launch { sender.disconnect() }
    }

    /** "Forget" on the Lost state. */
    public fun forget() {
        val id = state.value.savedScreen ?: return
        viewModelScope.launch { sender.forget(id) }
    }

    /**
     * "Play on TV" from the player, the Video screen or an item menu (§3.8): sends [command]; false (with
     * [SenderNotice.SendFailed]) when the TV did not get it.
     */
    public suspend fun playOnTv(command: SenderCommand.PlayQueue): Boolean = report(sender.send(command), null)

    /** "Add to TV queue" (§3.8): [SenderNotice.AddedToQueue] or [SenderNotice.SendFailed]. */
    public suspend fun addToQueue(videoId: VideoId): Boolean =
        report(sender.send(SenderCommand.AddToQueue(videoId)), SenderNotice.AddedToQueue)

    private fun report(result: SenderResult, success: SenderNotice?): Boolean {
        val ok = result == SenderResult.Ok
        val notice = if (ok) success else SenderNotice.SendFailed
        if (notice != null) mutableNotice.value = notice
        return ok
    }

    /** Opens the "Watch on phone" sheet with the video the TV shows now (enabled only under AC-S48's rules). */
    public fun requestWatchOnPhone() {
        val s = state.value
        val video = s.nowPlaying
        if (!s.canWatchOnPhone || video == null) return
        sheet.value = TakeBackSheet(video)
    }

    public fun dismissWatchOnPhone() {
        sheet.value = null
    }

    /**
     * The user chose [tvAfter] in the sheet (§3.12): `takeBack`, then the video to open, or null when nothing can be
     * opened. Always the sheet's video (AC-S51); the TV's position and playlist only when the TV still reports it.
     * A failed TV command still opens the video and sets [SenderNotice.StopFailed]/[SenderNotice.PauseFailed].
     */
    public suspend fun watchOnPhone(tvAfter: TvAfterTakeBack): TakeBackOpen? {
        val shown = sheet.value?.video ?: return null
        sheet.value = null
        return when (val result = sender.takeBack(tvAfter)) {
            is TakeBackResult.Open -> {
                if (!result.tvUpdated) {
                    mutableNotice.value = when (tvAfter) {
                        TvAfterTakeBack.Stop -> SenderNotice.StopFailed
                        TvAfterTakeBack.LeavePaused -> SenderNotice.PauseFailed
                    }
                }
                val same = result.videoId == shown.videoId
                TakeBackOpen(
                    videoId = shown.videoId,
                    playlistId = result.playlistId.takeIf { same },
                    start = if (same) result.start else Duration.ZERO,
                )
            }
            is TakeBackResult.Failed -> {
                mutableNotice.value = SenderNotice.NothingPlaying
                null
            }
        }
    }

    public fun openMenu() {
        mutableMenuOpen.value = true
    }

    public fun closeMenu() {
        mutableMenuOpen.value = false
    }

    public fun clearNotice() {
        mutableNotice.value = null
    }

    public companion object {
        /** At most one title lookup per this interval (§3.5). */
        public val LookupInterval: Duration = 2.seconds

        /** ±10 s, the player's step (features-public decision 16). */
        public val SeekStep: Duration = 10.seconds

        private const val MAX_VOLUME = 100
    }
}
