package tv.telvy.feature.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.Segment
import tv.telvy.core.model.Storyboard
import tv.telvy.core.model.StreamInfo
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoCodec
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.Settings
import tv.telvy.core.ui.bestFor
import tv.telvy.data.remote.api.RemotePlayState
import tv.telvy.data.remote.api.RemotePlaybackHub
import tv.telvy.data.remote.api.RemotePlaybackStatus
import tv.telvy.data.remote.api.RemotePlaybackTarget
import tv.telvy.data.youtube.api.Chapter
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.PlaybackHistory
import tv.telvy.data.youtube.api.PlaybackRecording
import tv.telvy.data.youtube.api.PlaybackSubject
import tv.telvy.data.youtube.api.VideoDetails
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.player.api.AfrSettings
import tv.telvy.player.api.AudioPreference
import tv.telvy.player.api.AutoFrameRate
import tv.telvy.player.api.CodecPreference
import tv.telvy.player.api.MediaMetadata
import tv.telvy.player.api.PlaybackItem
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackProgress
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.PlayerError
import tv.telvy.player.api.PlayerEvent
import tv.telvy.player.api.PlayerState
import tv.telvy.player.api.SegmentEvent
import tv.telvy.player.api.SegmentSkipper
import tv.telvy.player.api.SubtitleCue
import tv.telvy.player.api.SubtitlePreference
import tv.telvy.player.api.VideoQualityPreference
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

public data class PlayerArgs(
    val videoId: VideoId,
    val playlistId: PlaylistId?,
    val startPosition: Duration,
    /** remote-control §3.7: "next" and autoplay follow `RemotePlaybackHub.queue`; its end ends playback. */
    val remoteQueue: Boolean = false,
)

public enum class PlayerMenu { Main, Quality, Codec, AudioTrack, Speed, Subtitles }

public sealed interface PlayerScreenError {
    /** videoDetails/streams failed. */
    public data class Resolve(val error: AppError) : PlayerScreenError

    /** Engine failure, including SourceExpired after one automatic re-resolve. */
    public data class Playback(val error: PlayerError) : PlayerScreenError

    /** The app bound [UnavailablePlayerEngine]: no engine can play on this platform/build (AC-38). */
    public data object EngineUnavailable : PlayerScreenError
}

/** [countdown] null = shown, not counting. */
public data class UpNext(val video: Video, val countdown: Duration?) {
    /** Never prints thumbnail URLs. */
    override fun toString(): String = "UpNext(video=${video.id}, countdown=$countdown)"
}

public data class PlayerUiState(
    val videoId: VideoId,
    val title: String?,
    val channel: ChannelRef?,
    /** Mirrored from PlayerController.state. */
    val player: PlayerState,
    val cues: List<SubtitleCue>,
    val overlayVisible: Boolean,
    val menu: PlayerMenu?,
    /** Timeline markers. */
    val segments: List<Segment>,
    /** "Skip" button for SegmentEvent.Prompt. */
    val segmentPrompt: Segment?,
    val upNext: UpNext?,
    val error: PlayerScreenError?,
    val isResolving: Boolean,
    /** A next video exists (overlay "next" button, Media Next). */
    val hasNext: Boolean = false,
    /** Transient "Skipped: <category>" message after SegmentEvent.Skipped. */
    val skipped: Segment? = null,
    /** Resume position from history (library §3.7); non-null shows "Start over" until [PlayerViewModel.startOver]. */
    val resumedFrom: Duration? = null,
    /**
     * Chapters of the current video for the seek bar (sorted, sanitised, player-overlay-restyle §3.2); empty for live
     * items and until resolved.
     */
    val chapters: List<Chapter> = emptyList(),
    /** View count from the video details, shown under the title (the cards show only the date, 2026-12-02). */
    val viewCount: Long? = null,
)

/**
 * A seek gesture in progress (progressive-seek §3.2), overlay hidden or visible. Not part of [PlayerUiState]
 * (tv-performance F3): it changes four times a second while a key is held.
 */
public data class SeekScrub(
    /** Playback position when the gesture started. */
    val origin: Duration,
    /** Preview position; the commit seeks here. */
    val target: Duration,
    /** Direction of the latest key. */
    val forward: Boolean,
    /** Current step ([ProgressiveSeek.TapStep] until the hold starts). */
    val step: Duration,
    /** True once [ProgressiveSeek.HoldDelay] passed with the key still down. */
    val holding: Boolean,
) {
    val delta: Duration get() = target - origin
}

/**
 * Player screen logic (features-public §3.7.3). All engine commands run on the main thread (viewModelScope) and
 * none is sent after [onCleared] released the controller.
 */
@Suppress("TooManyFunctions", "LongParameterList") // the normative command surface of §3.7.2
public class PlayerViewModel(
    private val args: PlayerArgs,
    private val source: YouTubeSource,
    private val engine: PlayerEngine,
    private val settings: Settings,
    private val segments: SegmentSkipSource,
    private val clock: Clock,
    private val history: PlaybackHistory = PlaybackHistory.None,
    /** remote-control §3.7: null where remote control is not wired (phones). */
    private val remote: RemotePlaybackHub? = null,
) : ViewModel() {
    /** For VideoSurface. */
    public val controller: PlayerController = engine.createController()

    private val engineAvailable = engine !== UnavailablePlayerEngine

    /** The playlist context's cursor once "next" was looked up (remote-sender §3.8 reads its loaded entries). */
    private var playlistCursor: PlaylistCursor? = null

    private val ui = MutableStateFlow(
        PlayerUiState(
            videoId = args.videoId,
            title = null,
            channel = null,
            player = controller.state.value,
            cues = emptyList(),
            overlayVisible = true,
            menu = null,
            segments = emptyList(),
            segmentPrompt = null,
            upNext = null,
            error = if (engineAvailable) null else PlayerScreenError.EngineUnavailable,
            isResolving = engineAvailable,
        ),
    )
    public val state: StateFlow<PlayerUiState> = ui.asStateFlow()

    /**
     * Playback position, buffered position and duration, kept out of [state] (tv-performance F3, AC-20): it changes
     * every 250 ms, so only the seek bar, the time label and the chapter title read it.
     */
    public val progress: StateFlow<PlaybackProgress> = controller.progress

    private val scrubState = MutableStateFlow<SeekScrub?>(null)

    /** The seek gesture in progress, or null (progressive-seek §3.2); read only by the bar, time, chapter and pill. */
    public val scrub: StateFlow<SeekScrub?> = scrubState.asStateFlow()
    private var scrubJob: Job? = null

    private val storyboardState = MutableStateFlow<Storyboard?>(null)

    /**
     * Seek-preview storyboard of the current item (progressive-seek §3.9), null for a live item, without one or while
     * resolving. Outside [state] like [scrub]; replaced when the item changes so the old sprites can be freed.
     */
    public val storyboard: StateFlow<Storyboard?> = storyboardState.asStateFlow()

    /** The current gesture has held at some point (a release then commits `seekTo(target)`, not a tap). */
    private var scrubHeld = false

    private val navigation = MutableSharedFlow<PlayerRoute>(extraBufferCapacity = 1)

    /** Result for the screen: navigate to this route (replacing the player) when autoplay fires. */
    public val navigateTo: SharedFlow<PlayerRoute> = navigation.asSharedFlow()

    // AutoFrameRate runs in its own child scope so onCleared can wait for its display-mode restore before releasing.
    private val afrJob = SupervisorJob()
    private val mainContext = viewModelScope.coroutineContext.minusKey(Job)
    private val afrSettings: StateFlow<AfrSettings> = combine(
        settings.observe(AppSettings.AfrEnabled),
        settings.observe(AppSettings.AfrPauseMs),
    ) { enabled, pauseMs -> AfrSettings(enabled, pauseMs.coerceAtLeast(0).milliseconds) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, AfrSettings())
    private val autoFrameRate =
        AutoFrameRate(controller, engine.frameRateController, afrSettings, CoroutineScope(mainContext + afrJob))
    private val skipper = SegmentSkipper(controller, segments.provider, segments.actions, viewModelScope)

    private var details: VideoDetails? = null
    private var item: PlaybackItem? = null
    private var basePreferences: PlaybackPreferences? = null
    private var nextVideo: Video? = null
    private var lastRefreshAt: Instant? = null
    private var released = false
    private var resolveJob: Job? = null
    private var refreshJob: Job? = null
    private var overlayJob: Job? = null
    private var countdownJob: Job? = null
    private var skippedJob: Job? = null
    private var recording: PlaybackRecording? = null
    private var lastForwarded: Duration? = null
    private var lastForwardedPlaying = false
    private var remoteRegistration: RemotePlaybackHub.Registration? = null
    private val remoteQueue = args.remoteQueue && remote != null

    /** The next video of the remote queue (remote-queue routes only). */
    private var remoteNext: VideoId? = null

    /** The adapter registered with the hub while the route is started (§3.7). Main thread only. */
    private val remoteTarget = object : RemotePlaybackTarget {
        // Created on the first read (by the hub's status reporter) only: phones, which have no hub, do no remote work.
        override val status: StateFlow<RemotePlaybackStatus> by lazy {
            combine(controller.state, controller.progress) { s, p -> remoteStatus(s, p) }
                .stateIn(
                    viewModelScope,
                    SharingStarted.Eagerly,
                    remoteStatus(controller.state.value, controller.progress.value)
                )
        }

        override fun play() {
            if (released) return
            cancelScrub()
            val s = controller.state.value
            if (!(s.playWhenReady && s.status != PlaybackStatus.Ended)) togglePlayPause()
        }

        override fun pause() {
            cancelScrub()
            this@PlayerViewModel.pause()
        }

        override fun seekTo(position: Duration) {
            this@PlayerViewModel.seekTo(position)
        }

        override fun setVolume(volume: Float) {
            command { controller.setVolume(volume.coerceIn(0f, 1f)) }
        }

        override fun stop() {
            if (released) return
            cancelScrub()
            recording?.finish(controller.progress.value.position)
            cancelUpNext()
            controller.stop()
        }
    }

    init {
        viewModelScope.launch {
            controller.state.collect { s ->
                ui.update { it.copy(player = s) }
                forwardProgress(controller.progress.value.position, s.isPlaying)
            }
        }
        viewModelScope.launch { controller.state.map { it.error }.distinctUntilChanged().collect(::onPlayerError) }
        viewModelScope.launch { controller.progress.collect(::onProgress) }
        viewModelScope.launch { controller.cues.collect { c -> ui.update { it.copy(cues = c) } } }
        viewModelScope.launch { controller.events.collect { if (it is PlayerEvent.ItemEnded) onEnded() } }
        viewModelScope.launch { skipper.segments.collect { s -> ui.update { it.copy(segments = s) } } }
        viewModelScope.launch { skipper.events.collect(::onSegmentEvent) }
        if (engineAvailable) resolve()
        scheduleOverlayHide()
        if (remoteQueue) {
            viewModelScope.launch { remote?.queue?.collect { updateRemoteNext() } }
        }
    }

    /**
     * remote-control §3.7: the player registers its remote target while its route is started (the visible entry) and
     * unregisters when it stops (e.g. VideoRoute pushed above it on TV) and in [onCleared]. Called by [PlayerScreen].
     */
    internal fun setRemoteTargetActive(active: Boolean) {
        // progressive-seek §3.3 rule 6: the route stopped (or the player is cleared).
        if (!active) cancelScrub()
        val hub = remote ?: return
        if (active && !released) {
            if (remoteRegistration == null) remoteRegistration = hub.register(remoteTarget)
        } else {
            remoteRegistration?.close()
            remoteRegistration = null
        }
    }

    /** Shows the overlay, restarts the auto-hide timer and stops an "Up next" countdown (the card stays). */
    public fun onUserActivity() {
        if (countdownJob?.isActive == true) countdownJob?.cancel()
        ui.update { s -> s.copy(overlayVisible = true, upNext = s.upNext?.copy(countdown = null)) }
        scheduleOverlayHide()
    }

    public fun hideOverlay() {
        overlayJob?.cancel()
        ui.update { it.copy(overlayVisible = false) }
    }

    /** Pauses, or resumes — re-resolving first when the stream URLs expire within 60 s (§3.7.3 step 5). */
    public fun togglePlayPause() {
        if (released) return
        val s = controller.state.value
        val expiresAt = item?.streams?.expiresAt
        when {
            s.playWhenReady && s.status != PlaybackStatus.Ended -> controller.pause()
            expiresAt != null && expiresAt - clock.now() <= ProactiveRefreshWindow ->
                refresh(controller.progress.value.position, playWhenReady = true)
            else -> {
                if (s.status == PlaybackStatus.Ended) controller.seekTo(Duration.ZERO)
                controller.play()
            }
        }
    }

    /**
     * Pauses only: never resumes or replays an ended item (Media Pause, Details). Stops an "Up next" countdown like
     * any user input (the card stays).
     */
    public fun pause() {
        if (released) return
        if (countdownJob?.isActive == true) countdownJob?.cancel()
        ui.update { s -> s.copy(upNext = s.upNext?.copy(countdown = null)) }
        val s = controller.state.value
        if (s.playWhenReady && s.status != PlaybackStatus.Ended) controller.pause()
    }

    /**
     * What the phone's cast button sends to a TV (remote-sender §3.8): this video, its playlist context with the
     * entries the playlist cursor loaded (a window of at most [CastContext.MAX_VIDEOS] around this video) and the
     * current position.
     */
    public fun castContext(): CastContext {
        val playlist = args.playlistId
        val entries = playlistCursor?.loaded.orEmpty()
        val index = entries.indexOf(args.videoId)
        val position = controller.progress.value.position.coerceAtLeast(Duration.ZERO)
        if (playlist == null || index < 0) return CastContext(args.videoId, playlist, listOf(args.videoId), 0, position)
        val from = (index - CastContext.MAX_VIDEOS / 2).coerceIn(
            0,
            (entries.size - CastContext.MAX_VIDEOS).coerceAtLeast(0)
        )
        val window = entries.subList(from, minOf(entries.size, from + CastContext.MAX_VIDEOS))
        return CastContext(args.videoId, playlist, window, index - from, position)
    }

    /** Details (TV, §3.1): pause and drop "Up next", so nothing plays or navigates under the details screen. */
    public fun pauseForDetails() {
        pause()
        cancelUpNext()
    }

    public fun seekBy(offset: Duration) {
        if (released) return
        cancelScrub()
        val from = controller.progress.value.position
        recordSeek(from, from + offset)
        controller.seekBy(offset)
    }

    public fun seekTo(position: Duration) {
        if (released) return
        cancelScrub()
        val from = controller.progress.value.position
        recordSeek(from, position)
        controller.seekTo(position)
    }

    /** "Start over" (library §3.7 step 3): seeks to 0 and drops the resume state. */
    public fun startOver() {
        if (released) return
        cancelScrub()
        val from = controller.progress.value.position
        recordSeek(from, Duration.ZERO)
        controller.seekTo(Duration.ZERO)
        ui.update { it.copy(resumedFrom = null) }
    }

    /**
     * A seek key went down (not an auto-repeat; progressive-seek §3.3). Starts a gesture, or continues the active one
     * in [forward]'s direction with the step reset. Live items, an unknown duration and a released player seek
     * [ProgressiveSeek.TapStep] at once instead (§3.5).
     */
    public fun seekPress(forward: Boolean) {
        if (released) return
        val sign = if (forward) 1 else -1
        val duration = controller.progress.value.duration?.takeIf { it > Duration.ZERO }
        if (duration == null || controller.state.value.isLive || item?.isLive == true) {
            seekBy(ProgressiveSeek.TapStep * sign)
            return
        }
        val current = scrubState.value
        if (current == null) scrubHeld = false
        val origin = current?.origin ?: controller.progress.value.position
        val from = current?.target ?: origin
        val target = (from + ProgressiveSeek.TapStep * sign).coerceIn(Duration.ZERO, duration)
        scrubState.value = SeekScrub(origin, target, forward, ProgressiveSeek.TapStep, holding = false)
        scrubJob?.cancel()
        scrubJob = viewModelScope.launch { hold(sign) }
    }

    /** The gesture's key went up: one seek (a tap: `seekBy(±TapStep)`, a hold: `seekTo(target)`), then no scrub. */
    public fun seekRelease() {
        val s = scrubState.value ?: return
        val held = scrubHeld
        cancelScrub()
        if (released) return
        when {
            !held -> seekBy(if (s.forward) ProgressiveSeek.TapStep else -ProgressiveSeek.TapStep)
            s.target != s.origin -> seekTo(s.target)
        }
    }

    /** Drops the preview without seeking. */
    public fun cancelScrub() {
        scrubJob?.cancel()
        scrubJob = null
        scrubState.value = null
    }

    /** §3.3 rule 2: after [ProgressiveSeek.HoldDelay] the preview moves one step per tick until the release. */
    private suspend fun hold(sign: Int) {
        delay(ProgressiveSeek.HoldDelay)
        scrubHeld = true
        scrubState.update { it?.copy(holding = true) }
        var held = Duration.ZERO
        while (true) {
            delay(ProgressiveSeek.Tick)
            held += ProgressiveSeek.Tick
            val duration = controller.progress.value.duration?.takeIf { it > Duration.ZERO } ?: return
            val end = ProgressiveSeek.holdEnd(duration)
            scrubState.update { s ->
                s ?: return@update null
                val step = ProgressiveSeek.step(held, duration)
                // Clamped to [0, end], but never moved against the key (a press may already have passed `end`).
                val target = if (sign > 0) {
                    minOf(s.target + step, maxOf(end, s.target))
                } else {
                    maxOf(s.target - step, Duration.ZERO)
                }
                s.copy(target = target, step = step)
            }
        }
    }

    public fun openMenu(menu: PlayerMenu) {
        ui.update { it.copy(menu = menu, overlayVisible = true) }
    }

    public fun closeMenu() {
        ui.update { it.copy(menu = null) }
    }

    public fun selectQuality(preference: VideoQualityPreference) {
        command { controller.setVideoQuality(preference) }
        closeMenu()
    }

    public fun selectCodec(preference: CodecPreference) {
        command { controller.setCodecPreference(preference) }
        closeMenu()
    }

    public fun selectAudio(preference: AudioPreference) {
        command { controller.setAudio(preference) }
        closeMenu()
    }

    public fun selectSpeed(speed: Float) {
        if (speed !in MinSpeed..MaxSpeed) return
        command { controller.setSpeed(speed) }
        closeMenu()
    }

    public fun selectSubtitles(preference: SubtitlePreference) {
        command { controller.setSubtitles(preference) }
        closeMenu()
    }

    public fun skipSegment() {
        val segment = ui.value.segmentPrompt ?: return
        if (released) return
        cancelScrub()
        val from = controller.progress.value.position
        recordSeek(from, segment.end)
        skipper.skip(segment)
        segments.onSkipped(ui.value.videoId, segment)
        ui.update { it.copy(segmentPrompt = null) }
    }

    public fun playUpNext() {
        if (remoteQueue) {
            playRemoteNext()
            return
        }
        val next = nextVideo ?: return
        countdownJob?.cancel()
        navigation.tryEmit(nextRoute(next))
    }

    public fun cancelUpNext() {
        countdownJob?.cancel()
        ui.update { it.copy(upNext = null) }
    }

    public fun retry() {
        if (released) return
        when (val error = ui.value.error) {
            PlayerScreenError.EngineUnavailable -> Unit
            is PlayerScreenError.Playback -> {
                val position = controller.progress.value.position
                val current = item
                if (error.error is PlayerError.SourceExpired || current == null) {
                    refresh(position, controller.state.value.playWhenReady)
                } else {
                    ui.update { it.copy(error = null) }
                    controller.load(current, currentPreferences(current), position, playWhenReady = true)
                }
            }
            is PlayerScreenError.Resolve, null -> resolve()
        }
    }

    override fun onCleared() {
        setRemoteTargetActive(false)
        released = true
        // No-op when the item already ended (finish is idempotent); autoplay replacement also lands here.
        recording?.finish(controller.progress.value.position)
        skipper.close()
        autoFrameRate.close()
        afrJob.complete()
        // §3.7.3 step 9: release on the main thread, after AutoFrameRate restored the display mode. Unconfined runs
        // the release right here (onCleared is called on the main thread) or, if the restore is still running, where
        // the AFR job completes: on its main dispatcher. Dispatchers.Main itself is not touched, so clearing also
        // works after a test has reset Main.
        CoroutineScope(Dispatchers.Unconfined).launch {
            afrJob.join()
            controller.release()
        }
    }

    private fun command(block: () -> Unit) {
        if (!released) block()
    }

    private fun resolve() {
        cancelScrub()
        storyboardState.value = null
        resolveJob?.cancel()
        refreshJob?.cancel()
        ui.update { it.copy(isResolving = true, error = null) }
        resolveJob = viewModelScope.launch {
            val detailsCall = async { source.videoDetails(args.videoId) }
            val streamsCall = async { source.streams(args.videoId) }
            val detailsResult = detailsCall.await()
            val streamsResult = streamsCall.await()
            val failure = detailsResult as? AppResult.Failure ?: streamsResult as? AppResult.Failure
            if (failure != null) {
                Log.w(Tag) { "Resolve failed: ${failure.error::class.simpleName}" }
                ui.update { it.copy(isResolving = false, error = PlayerScreenError.Resolve(failure.error)) }
                return@launch
            }
            val d = (detailsResult as AppResult.Success).value
            val streams = (streamsResult as AppResult.Success).value
            details = d
            ui.update { it.copy(title = d.video.title, channel = d.video.channel, viewCount = d.video.viewCount) }
            val newItem = buildItem(streams, d) ?: return@launch
            val preferences = readPreferences().also { basePreferences = it }
            val isLive = newItem.isLive || d.video.isLive
            val resume = resumePosition(d, isLive)
            item = newItem
            storyboardState.value = newItem.streams.storyboard.takeUnless { isLive }
            val chapters = sanitizeChapters(d.chapters, d.video.duration, isLive)
            ui.update { it.copy(isResolving = false, resumedFrom = resume, chapters = chapters) }
            val start = resume ?: args.startPosition.coerceAtLeast(Duration.ZERO)
            command { controller.load(newItem, preferences, start, true) }
            startRecording(d, isLive)
            loadNext()
        }
    }

    /**
     * library §3.7 step 1: only for a start at 0 of a non-live item. Bounded here too, so a lookup that never answers
     * cannot block playback (AC-29).
     */
    private suspend fun resumePosition(d: VideoDetails, isLive: Boolean): Duration? {
        if (args.startPosition > Duration.ZERO || isLive) return null
        return withTimeoutOrNull(PlaybackHistory.ResumeLookupTimeout) {
            history.resumePosition(args.videoId, d.video.duration)
        }?.takeIf { it > Duration.ZERO }
    }

    /** library §3.7 step 2: once per ViewModel, right after the first load; a reload keeps the recording. */
    private fun startRecording(d: VideoDetails, isLive: Boolean) {
        if (recording != null || released) return
        val subject = PlaybackSubject(args.videoId, d.video.title, d.video.channel, d.video.duration, isLive)
        recording = history.startRecording(subject)
    }

    /**
     * Forwards progress from the first playing report on, at most once per second of position; a pause is forwarded
     * at once, so the history can write it (library §3.4).
     */
    private fun forwardProgress(position: Duration, isPlaying: Boolean) {
        val target = recording ?: return
        val last = lastForwarded
        val forward = if (last == null) {
            isPlaying
        } else {
            (position - last).absoluteValue >= ProgressStep || (lastForwardedPlaying && !isPlaying)
        }
        if (!forward) return
        lastForwarded = position
        lastForwardedPlaying = isPlaying
        target.onProgress(position, isPlaying)
    }

    /** Recorded before the command, so the progress the seek emits is not forwarded as playback first. */
    private fun recordSeek(from: Duration, to: Duration) {
        val target = recording ?: return
        val duration = controller.progress.value.duration
        val clamped = to.coerceAtLeast(Duration.ZERO).let { if (duration != null) it.coerceAtMost(duration) else it }
        target.onSeek(from, clamped)
        lastForwarded = clamped
    }

    /** Re-resolves with refresh = true and reloads at [position] (§3.7.3 steps 4 and 5). */
    private fun refresh(position: Duration, playWhenReady: Boolean) {
        cancelScrub()
        refreshJob?.cancel()
        ui.update { it.copy(isResolving = true, error = null) }
        refreshJob = viewModelScope.launch {
            val result = source.streams(args.videoId, refresh = true)
            val d = details
            if (result is AppResult.Failure || d == null) {
                (result as? AppResult.Failure)?.let { Log.w(Tag) { "Refresh failed: ${it.error::class.simpleName}" } }
                ui.update { it.copy(isResolving = false, error = PlayerScreenError.Playback(expiredError())) }
                return@launch
            }
            val newItem = buildItem((result as AppResult.Success).value, d) ?: return@launch
            val preferences = currentPreferences(newItem)
            item = newItem
            storyboardState.value = newItem.streams.storyboard.takeUnless { newItem.isLive || d.video.isLive }
            lastRefreshAt = clock.now()
            ui.update { it.copy(isResolving = false) }
            command { controller.load(newItem, preferences, position, playWhenReady) }
        }
    }

    private fun currentPreferences(fallbackItem: PlaybackItem): PlaybackPreferences =
        controller.state.value.preferences?.takeIf { controller.state.value.videoId == fallbackItem.videoId }
            ?: basePreferences
            ?: PlaybackPreferences(allowSoftwareDecoding = engine.defaults.allowSoftwareDecoding)

    private fun buildItem(streams: StreamInfo, d: VideoDetails): PlaybackItem? {
        val artwork = d.video.thumbnails.bestFor(ArtworkWidth)?.url
        return try {
            PlaybackItem(
                videoId = args.videoId,
                streams = streams,
                isLive = streams.isLive,
                metadata = MediaMetadata(d.video.title, d.video.channel.name, artwork),
            )
        } catch (@Suppress("SwallowedException") e: IllegalArgumentException) {
            // The message may name a field but never a URL; still, only the type is logged (§5 row 3.8).
            Log.w(Tag) { "Invalid stream info: ${e::class.simpleName}" }
            val error = PlayerError.UnsupportedFormat("Invalid stream info")
            ui.update { it.copy(isResolving = false, error = PlayerScreenError.Playback(error)) }
            null
        }
    }

    private suspend fun readPreferences(): PlaybackPreferences {
        val maxHeight = settings.get(AppSettings.PreferredMaxHeight)
        val codecName = settings.get(AppSettings.PreferredCodec)
        val codec = VideoCodec.entries.firstOrNull { it.name == codecName }
            ?.let { CodecPreference.Prefer(it) } ?: CodecPreference.Auto
        val audioLanguage = settings.get(AppSettings.PreferredAudioLanguage).trim()
        val subtitleLanguage = settings.get(AppSettings.SubtitleLanguage).trim()
        val speed = settings.get(AppSettings.PlaybackSpeed).takeIf { it in MinSpeed..MaxSpeed } ?: 1f
        return PlaybackPreferences(
            quality = VideoQualityPreference.Auto(maxHeight.takeIf { it > 0 }),
            codec = codec,
            // settings-feature §6: "auto" (or anything unknown) keeps the engine default.
            allowSoftwareDecoding = when (settings.get(AppSettings.SoftwareDecoding)) {
                "on" -> true
                "off" -> false
                else -> engine.defaults.allowSoftwareDecoding
            },
            preferHdr = engine.defaults.preferHdr,
            audio = if (audioLanguage.isNotEmpty()) {
                AudioPreference.Language(
                    audioLanguage
                )
            } else {
                AudioPreference.Default
            },
            subtitles = if (subtitleLanguage.isNotEmpty()) {
                SubtitlePreference.Language(subtitleLanguage)
            } else {
                SubtitlePreference.Off
            },
            speed = speed,
        )
    }

    /**
     * "Next": in playlist context the next playlist item, none at its end (§3.8, AC-47); otherwise the first related
     * video (AC-36).
     */
    private suspend fun loadNext() {
        if (remoteQueue) {
            updateRemoteNext()
            return
        }
        val playlist = args.playlistId
        if (playlist != null) {
            val cursor = PlaylistCursor(source, playlist).also { playlistCursor = it }
            nextVideo = cursor.nextAfter(args.videoId)
            ui.update { it.copy(hasNext = nextVideo != null) }
            return
        }
        val related = source.related(args.videoId)
        if (related is AppResult.Success) {
            nextVideo = related.value.firstNotNullOfOrNull { (it as? ContentItem.VideoItem)?.video }
            ui.update { it.copy(hasNext = nextVideo != null) }
        }
    }

    /** The route of [next]; it keeps the playlist context, so autoplay continues through the playlist. */
    private fun nextRoute(next: Video): PlayerRoute = PlayerRoute(next.id.value, playlistId = args.playlistId?.value)

    private fun onPlayerError(error: PlayerError?) {
        when (error) {
            null -> ui.update { if (it.error is PlayerScreenError.Playback) it.copy(error = null) else it }
            is PlayerError.SourceExpired -> onSourceExpired()
            else -> {
                cancelScrub()
                Log.w(Tag) { "Playback error: ${error::class.simpleName}" }
                ui.update { it.copy(error = PlayerScreenError.Playback(error)) }
            }
        }
    }

    /** One automatic refresh per [ExpiryLoopWindow]; a repeat inside it becomes a visible error (§7 decision 17). */
    private fun onSourceExpired() {
        val last = lastRefreshAt
        if (last != null && clock.now() - last < ExpiryLoopWindow) {
            Log.w(Tag) { "Source expired again after a refresh" }
            ui.update { it.copy(error = PlayerScreenError.Playback(expiredError())) }
            return
        }
        refresh(controller.progress.value.position, controller.state.value.playWhenReady)
    }

    private fun onProgress(progress: PlaybackProgress) {
        forwardProgress(progress.position, controller.state.value.isPlaying)
        val prompt = ui.value.segmentPrompt ?: return
        if (progress.position < prompt.start || progress.position >= prompt.end) {
            ui.update { s -> if (s.segmentPrompt == prompt) s.copy(segmentPrompt = null) else s }
        }
    }

    private fun onSegmentEvent(event: SegmentEvent) {
        when (event) {
            is SegmentEvent.Prompt -> ui.update { it.copy(segmentPrompt = event.segment) }
            is SegmentEvent.Skipped -> {
                segments.onSkipped(ui.value.videoId, event.segment)
                ui.update { it.copy(skipped = event.segment) }
                skippedJob?.cancel()
                skippedJob = viewModelScope.launch {
                    delay(SkippedMessageDuration)
                    ui.update { it.copy(skipped = null) }
                }
            }
        }
    }

    private suspend fun onEnded() {
        cancelScrub()
        recording?.let { r ->
            val progress = controller.progress.value
            r.finish(progress.duration ?: details?.video?.duration ?: progress.position)
        }
        // remote-control §7 decision 9: the phone's queue decides; at its end playback ends (no related video).
        if (remoteQueue) playRemoteNext()
        val next = nextVideo?.takeIf { !remoteQueue } ?: return
        if (!settings.get(AppSettings.AutoplayNext)) return
        ui.update { it.copy(upNext = UpNext(next, UpNextCountdown), overlayVisible = true) }
        countdownJob?.cancel()
        countdownJob = viewModelScope.launch {
            var remaining = UpNextCountdown
            while (remaining > Duration.ZERO) {
                val step = minOf(CountdownTick, remaining)
                delay(step)
                remaining -= step
                ui.update { s -> s.copy(upNext = s.upNext?.copy(countdown = remaining)) }
            }
            navigation.emit(nextRoute(next))
        }
    }

    private fun updateRemoteNext() {
        remoteNext = remote?.queue?.value?.moveTo(args.videoId)?.next()
        ui.update { it.copy(hasNext = remoteNext != null) }
    }

    /** The next remote-queue item replaces this player; the hub's queue moves with it. */
    private fun playRemoteNext() {
        val next = remoteNext ?: return
        countdownJob?.cancel()
        remote?.moveTo(next)
        navigation.tryEmit(PlayerRoute(next.value, playlistId = args.playlistId?.value, remoteQueue = true))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun scheduleOverlayHide() {
        overlayJob?.cancel()
        overlayJob = viewModelScope.launch {
            // progressive-seek §3.4: held while a seek gesture is active, restarted when it ends.
            combine(ui.map { it.player.isPlaying && it.menu == null }, scrubState.map { it == null }) { a, b -> a && b }
                .distinctUntilChanged().collectLatest { canHide ->
                    if (canHide) {
                        delay(OverlayTimeout)
                        ui.update { it.copy(overlayVisible = false) }
                    }
                }
        }
    }

    private fun expiredError(): PlayerError = PlayerError.SourceExpired("Stream URLs expired")

    private fun remoteStatus(s: PlayerState, p: PlaybackProgress): RemotePlaybackStatus = RemotePlaybackStatus(
        videoId = s.videoId,
        state = when (s.status) {
            PlaybackStatus.Idle, PlaybackStatus.Error -> if (s.videoId == null) {
                RemotePlayState.Idle
            } else {
                RemotePlayState.Paused
            }
            PlaybackStatus.Loading -> RemotePlayState.Unstarted
            PlaybackStatus.Buffering -> RemotePlayState.Buffering
            PlaybackStatus.Ready -> if (s.playWhenReady) RemotePlayState.Playing else RemotePlayState.Paused
            PlaybackStatus.Ended -> RemotePlayState.Ended
        },
        position = p.position,
        duration = p.duration,
        buffered = p.bufferedPosition,
        volume = (s.volume.coerceIn(0f, 1f) * PercentScale).roundToInt(),
        muted = s.volume <= 0f,
    )

    public companion object {
        public val OverlayTimeout: Duration = 5.seconds
        public val SeekStep: Duration = 10.seconds
        public val UpNextCountdown: Duration = 5.seconds

        /** player-api §7 decision 9. */
        public val Speeds: List<Float> = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f, 4f)

        private const val Tag = "Player"
        private const val MinSpeed = 0.25f
        private const val MaxSpeed = 4f
        private const val ArtworkWidth = 1280
        private val ExpiryLoopWindow = 30.seconds
        private val ProactiveRefreshWindow = 60.seconds
        private val CountdownTick = 1.seconds
        private val SkippedMessageDuration = 3.seconds
        private val ProgressStep = 1.seconds
        private const val PercentScale = 100
    }
}
