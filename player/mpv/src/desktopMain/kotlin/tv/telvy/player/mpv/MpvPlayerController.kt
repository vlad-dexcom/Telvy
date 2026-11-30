// detekt 1.23 resolves types with its Kotlin 2.0 frontend and misreads `?: return`, `synchronized` and
// inline suspend calls (false UnreachableCode/RedundantSuspendModifier).
@file:Suppress("UnreachableCode")

package tv.telvy.player.mpv

import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.model.VideoStream
import tv.telvy.player.api.AudioPreference
import tv.telvy.player.api.CodecPreference
import tv.telvy.player.api.CurrentFormat
import tv.telvy.player.api.DecoderKind
import tv.telvy.player.api.PlaybackItem
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackProgress
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.PlayerError
import tv.telvy.player.api.PlayerEvent
import tv.telvy.player.api.PlayerState
import tv.telvy.player.api.SeekReason
import tv.telvy.player.api.Selection
import tv.telvy.player.api.SelectionResult
import tv.telvy.player.api.StreamSelector
import tv.telvy.player.api.SubtitleCue
import tv.telvy.player.api.SubtitlePreference
import tv.telvy.player.api.VideoQualityPreference
import tv.telvy.player.api.audioTrackId
import tv.telvy.player.api.subtitleId
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

/**
 * Creates one controller per player screen (spec §3.1). [httpClient] is the core:network client (HTTPS-only, system
 * trust); the controller derives a copy with redirects disabled and follows them itself (§3.3).
 */
public fun MpvRuntime.createController(
    httpClient: HttpClient,
    dispatchers: DispatcherProvider,
    renderMode: RenderMode = RenderMode.Auto,
): MpvPlayerController = createController(httpClient, dispatchers, renderMode, DefaultUserAgent)

@Suppress("LongParameterList") // test seams (profile, chunk size, GL factory, log level)
internal fun MpvRuntime.createController(
    httpClient: HttpClient,
    dispatchers: DispatcherProvider,
    renderMode: RenderMode,
    userAgent: String,
    profile: MpvOptions.Profile = if (renderMode == RenderMode.Software) {
        MpvOptions.Profile.ProductionSoftware
    } else {
        MpvOptions.Profile.Production
    },
    chunkSize: Long = StreamBridge.DEFAULT_CHUNK,
    glContextFactory: GlContextFactory = GlContextFactory.Default,
    mpvLogLevel: String? = null,
): MpvPlayerController = MpvPlayerController(
    runtime = this,
    httpClient = httpClient,
    dispatchers = dispatchers,
    renderMode = renderMode,
    profile = profile,
    userAgent = userAgent,
    chunkSize = chunkSize,
    glContextFactory = glContextFactory,
    mpvLogLevel = mpvLogLevel,
)

internal const val DefaultUserAgent: String = "Telvy"

/** Diagnostics for tests and the debug overlay; never contains URLs. */
public data class MpvDiagnostics(
    /** What VideoSurface actually uses. */
    val renderPath: RenderPath?,
    /** mpv `hwdec-current`, e.g. "videotoolbox", "d3d11va", "vaapi", "no". */
    val hwdec: String?,
    /** `frame-drop-count` + `decoder-frame-drop-count`. */
    val droppedFrames: Long,
    /** Measured frames presented to Compose per second. */
    val renderFps: Float?,
)

/** libmpv-backed [PlayerController] (spec §3.1, §3.3). */
@Suppress("TooManyFunctions", "LargeClass", "LongParameterList")
public class MpvPlayerController internal constructor(
    private val runtime: MpvRuntime,
    httpClient: HttpClient,
    private val dispatchers: DispatcherProvider,
    private val renderMode: RenderMode,
    profile: MpvOptions.Profile,
    userAgent: String,
    chunkSize: Long,
    private val glContextFactory: GlContextFactory,
    mpvLogLevel: String? = null,
) : PlayerController {
    private val _state = MutableStateFlow(PlayerState.Initial)
    override val state: StateFlow<PlayerState> = _state.asStateFlow()

    private val _progress = MutableStateFlow(PlaybackProgress(Duration.ZERO, Duration.ZERO, null))
    override val progress: StateFlow<PlaybackProgress> = _progress.asStateFlow()

    private val _events = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = EVENT_BUFFER)
    override val events: SharedFlow<PlayerEvent> = _events

    private val _cues = MutableStateFlow<List<SubtitleCue>>(emptyList())
    override val cues: StateFlow<List<SubtitleCue>> = _cues.asStateFlow()

    private val _diagnostics = MutableStateFlow(MpvDiagnostics(null, null, 0, null))

    /** Diagnostics for tests and the debug overlay; never contains URLs. */
    public val diagnostics: StateFlow<MpvDiagnostics> = _diagnostics.asStateFlow()

    /** Every media request of the bridge (tests: player-api AC-38, AC-18). */
    internal val requestLog: MutableList<Pair<String, Map<String, String>>> =
        java.util.Collections.synchronizedList(mutableListOf())

    private val bridge = StreamBridge(
        httpClient = httpClient,
        io = dispatchers.io,
        recorder = { url, headers -> requestLog += url to headers },
        onFailure = ::onBridgeFailure,
        chunkSize = chunkSize,
        userAgent = userAgent,
    )

    internal val handle: MpvHandle = MpvHandle(
        lib = runtime.lib,
        profile = profile,
        userAgent = userAgent,
        logLevel = mpvLogLevel ?: if (Log.minLevel <= tv.telvy.core.common.LogLevel.Debug) "debug" else "warn",
        onEvent = ::onEvent,
    )

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.default)
    private val lock = Any()
    private val profile = profile

    /**
     * Serial "engine" thread for mpv calls that must not run where they are triggered: inside stream callbacks
     * (libmpv must not be called from them), on the UI thread (§3.5: never block it) and on the render thread.
     * [release] runs as its last task, so everything posted before it completes first.
     */
    private val engine = Executors.newSingleThreadExecutor { r -> Thread(r, "mpv-engine").apply { isDaemon = true } }

    private fun post(task: () -> Unit) {
        try {
            engine.execute {
                runCatching(task).onFailure { Log.e(LogTag, it) { "engine task failed" } }
            }
        } catch (_: RejectedExecutionException) {
            // Released: nothing left to do.
        }
    }

    // --- mutable playback state, guarded by [lock] ---
    private var released = false
    private var item: PlaybackItem? = null
    private var selection: Selection? = null
    private var videoIndex = 0
    private var videoUri: String? = null
    private var audioUri: String? = null
    private var audioMpvId: Long? = null
    private var endedEmitted = false
    private var errorLatched = false
    private var seekTarget: Duration? = null
    private var reloading = false
    private var ticker: Job? = null
    private val rebuffers = ArrayDeque<Long>()
    private val renderers = mutableSetOf<MpvRenderer>()
    private val pathReported = java.util.Collections.newSetFromMap(java.util.WeakHashMap<MpvRenderer, Boolean>())

    @Volatile
    private var videoSize: Pair<Int, Int>? = null

    /** What [MpvVideoSurface] uses (kept off the public type: RenderHost is internal). */
    internal val renderHost: RenderHost = object : RenderHost {
        override val handle: MpvHandle get() = this@MpvPlayerController.handle
        override val renderMode: RenderMode get() = this@MpvPlayerController.renderMode
        override val glContextFactory: GlContextFactory get() = this@MpvPlayerController.glContextFactory
        override val videoSize: Pair<Int, Int>? get() = this@MpvPlayerController.videoSize

        override fun onRendererChanged(renderer: MpvRenderer?, path: RenderPath?) =
            this@MpvPlayerController.onRendererChanged(renderer, path)

        override fun detachRenderer(renderer: MpvRenderer) = this@MpvPlayerController.detachRenderer(renderer)

        override fun createRenderer(onFrame: () -> Unit): MpvRenderer = attachRenderer(onFrame)
    }

    @Volatile
    private var hwdecCurrent: String? = null

    init {
        bridge.install(handle)
        OBSERVED.forEach { (name, format) -> handle.observe(0, name, format) }
    }

    // --- PlayerController ---

    @Suppress("LongMethod") // one linear load sequence (selection, state, mpv command)
    override fun load(
        item: PlaybackItem,
        preferences: PlaybackPreferences,
        startPosition: Duration,
        playWhenReady: Boolean,
    ) {
        checkAlive()
        val result = StreamSelector.select(item, preferences, runtime.decoders)
        synchronized(lock) {
            bridge.reset()
            requestLog.clear()
            this.item = item
            endedEmitted = false
            errorLatched = false
            seekTarget = null
            reloading = false
            rebuffers.clear()
            _cues.value = emptyList()
        }
        val base = PlayerState.Initial.copy(
            playWhenReady = playWhenReady,
            videoId = item.videoId,
            isLive = item.isLive,
            speed = preferences.speed,
            volume = _state.value.volume,
            preferences = preferences,
        )
        val selected = when (result) {
            is SelectionResult.Success -> result.selection
            SelectionResult.NoPlayableVideo, SelectionResult.NoPlayableAudio -> {
                handle.commandAsync("stop")
                val error = PlayerError.UnsupportedFormat(
                    if (result == SelectionResult.NoPlayableVideo) "No playable video" else "No playable audio",
                )
                synchronized(lock) { errorLatched = true }
                _state.value = base.copy(status = PlaybackStatus.Error, error = error)
                return
            }
        }
        synchronized(lock) {
            selection = selected
            videoIndex = 0
        }
        _state.value = base.copy(status = PlaybackStatus.Loading, tracks = selected.tracks)
        _progress.value = PlaybackProgress(startPosition.coerceAtLeast(Duration.ZERO), Duration.ZERO, null)
        handle.commandAsync("set", "volume", volumeString(_state.value.volume))
        if (item.isLive) {
            // Our ffmpeg has no DASH demuxer (it needs libxml2); YouTube live always offers HLS (spec §3.3).
            val url = item.streams.hlsUrl ?: run {
                synchronized(lock) { errorLatched = true }
                _state.value = _state.value.copy(
                    status = PlaybackStatus.Error,
                    error = PlayerError.UnsupportedFormat("Live stream without HLS"),
                )
                return
            }
            // Live: ffmpeg fetches the manifest + segments itself with the §3.2 network options and no item headers.
            handle.commandAsync(
                "loadfile",
                url,
                "replace",
                "-1",
                fileOptions(startPosition, playWhenReady, preferences.speed)
            )
        } else {
            loadVod(startPosition, playWhenReady, preferences.speed, newAudio = true)
        }
        startTicker()
    }

    @Suppress("ReturnCount") // guard clauses
    private fun loadVod(start: Duration, playWhenReady: Boolean, speed: Float, newAudio: Boolean) {
        val (current, video, audio) = synchronized(lock) {
            val current = item ?: return
            val selected = selection ?: return
            val video = selected.video.getOrNull(videoIndex) ?: selected.video.first()
            Triple(current, video, selected.audio ?: return)
        }
        val v = bridge.register('v', video.url, current)
        val a = audioUri.takeUnless { newAudio } ?: bridge.register('a', audio.url, current)
        synchronized(lock) {
            videoUri = v
            audioUri = a
            audioMpvId = null
        }
        // mpv does not auto-select an external audio file; DASH video streams carry no audio, so it is aid 1.
        val options = fileOptions(start, playWhenReady, speed) + ",audio-files-append=$a,aid=1" +
            if (synchronized(lock) { renderers.none { it.path != null } }) ",vid=no" else ""
        handle.commandAsync("loadfile", v, "replace", "-1", options)
    }

    private fun fileOptions(start: Duration, playWhenReady: Boolean, speed: Float): String {
        val pause = if (playWhenReady) "no" else "yes"
        return "start=${seconds(start)},pause=$pause,speed=${String.format(Locale.ROOT, "%.4f", speed)}"
    }

    override fun play() {
        checkAlive()
        handle.commandAsync("set", "pause", "no")
        _state.update { it.copy(playWhenReady = true) }
    }

    override fun pause() {
        checkAlive()
        handle.commandAsync("set", "pause", "yes")
        _state.update { it.copy(playWhenReady = false) }
    }

    override fun seekTo(position: Duration, reason: SeekReason) {
        checkAlive()
        val current = _progress.value
        val duration = current.duration
        val clamped = position.coerceAtLeast(Duration.ZERO)
        val target = if (duration != null) clamped.coerceAtMost(duration) else clamped
        synchronized(lock) {
            seekTarget = target
            endedEmitted = false
        }
        _events.tryEmit(PlayerEvent.PositionDiscontinuity(current.position, target, reason))
        _progress.value = current.copy(position = target)
        handle.commandAsync("seek", seconds(target), "absolute+exact")
        if (_state.value.status == PlaybackStatus.Ended) _state.update { it.copy(status = PlaybackStatus.Buffering) }
    }

    override fun seekBy(offset: Duration) {
        seekTo(_progress.value.position + offset)
    }

    override fun stop() {
        checkAlive()
        resetToIdle()
        handle.commandAsync("stop")
    }

    private fun resetToIdle() {
        synchronized(lock) {
            item = null
            selection = null
            videoUri = null
            audioUri = null
            ticker?.cancel()
            ticker = null
            bridge.reset()
        }
        _state.update {
            PlayerState.Initial.copy(speed = it.speed, volume = it.volume)
        }
        _progress.value = PlaybackProgress(Duration.ZERO, Duration.ZERO, null)
        _cues.value = emptyList()
    }

    override fun release() {
        val renderersToClose = synchronized(lock) {
            if (released) return
            released = true
            renderers.toList().also { renderers.clear() }
        }
        resetToIdle()
        // Off the caller's thread, after every task posted before. Order matters: no coroutine (ticker, step-down)
        // may still be inside a client call, and every render context must be freed, before mpv_terminate_destroy.
        // handle.destroy() enforces the latter for every context, including renderers this controller does not track.
        releaseTask = engine.submit {
            runBlocking { scope.coroutineContext.job.cancelAndJoin() }
            renderersToClose.forEach { it.close() }
            handle.destroy()
            bridge.close()
        }
        engine.shutdown()
    }

    @Volatile
    private var releaseTask: Future<*>? = null

    /** Tests (AC-20): waits until the engine is destroyed. */
    internal fun awaitReleased(timeoutMs: Long = RELEASE_TIMEOUT_MS) {
        releaseTask?.get(timeoutMs, TimeUnit.MILLISECONDS)
    }

    override fun setSpeed(speed: Float) {
        checkAlive()
        require(speed in MIN_SPEED..MAX_SPEED) { "Speed must be in $MIN_SPEED..$MAX_SPEED" }
        handle.commandAsync("set", "speed", String.format(Locale.ROOT, "%.4f", speed))
        _state.update { it.copy(speed = speed, preferences = it.preferences?.copy(speed = speed)) }
    }

    override fun setVolume(volume: Float) {
        checkAlive()
        require(volume in 0f..1f) { "Volume must be in 0..1" }
        handle.commandAsync("set", "volume", volumeString(volume))
        _state.update { it.copy(volume = volume) }
    }

    override fun setVideoQuality(preference: VideoQualityPreference) {
        checkAlive()
        reselect { it.copy(quality = preference) }
    }

    override fun setCodecPreference(preference: CodecPreference) {
        checkAlive()
        reselect { it.copy(codec = preference) }
    }

    override fun setAudio(preference: AudioPreference) {
        checkAlive()
        reselect { it.copy(audio = preference) }
    }

    override fun setSubtitles(preference: SubtitlePreference) {
        checkAlive()
        reselect { it.copy(subtitles = preference) }
    }

    /** Re-runs [StreamSelector] and applies only what changed: video → reload at position, audio/subs in place. */
    @Suppress("ReturnCount") // guard clauses
    private fun reselect(update: (PlaybackPreferences) -> PlaybackPreferences) {
        val current = synchronized(lock) { item } ?: return
        val prefs = update(_state.value.preferences ?: return)
        val old = synchronized(lock) { selection } ?: return
        val result = StreamSelector.select(current, prefs, runtime.decoders)
        if (result !is SelectionResult.Success) {
            _state.update {
                it.copy(
                    status = PlaybackStatus.Error,
                    preferences = prefs,
                    error = PlayerError.UnsupportedFormat("No playable stream")
                )
            }
            return
        }
        val next = result.selection
        synchronized(lock) { selection = next }
        _state.update { it.copy(preferences = prefs, tracks = next.tracks) }
        if (current.isLive) return
        // Same candidate list → keep the current candidate (also one stepped down to after rebuffering, decision 7).
        val videoChanged = old.video.map { it.url } != next.video.map { it.url }
        val audioChanged = old.audio?.url != next.audio?.url
        if (videoChanged) {
            synchronized(lock) {
                videoIndex = 0
                reloading = true
            }
            if (audioChanged) synchronized(lock) { audioUri = null }
            loadVod(_progress.value.position, _state.value.playWhenReady, _state.value.speed, newAudio = audioChanged)
        } else if (audioChanged) {
            switchAudio(current, next)
        }
        if (!videoChanged && old.subtitle?.url != next.subtitle?.url) applySubtitle(current, next)
    }

    private fun switchAudio(current: PlaybackItem, next: Selection) {
        val audio = next.audio ?: return
        val uri = bridge.register('a', audio.url, current)
        val oldId = synchronized(lock) {
            audioUri = uri
            audioMpvId
        }
        // Set before the command: its reply (which removes the old track) may arrive at once.
        pendingAudioRemove = oldId
        handle.commandAsyncWithReply(REPLY_AUDIO_ADD, "audio-add", uri, "select")
    }

    @Volatile
    private var pendingAudioRemove: Long? = null

    private fun applySubtitle(current: PlaybackItem, next: Selection) {
        val subtitle = next.subtitle
        if (subtitle == null) {
            handle.commandAsync("set", "sid", "no")
            _cues.value = emptyList()
            _state.update { s -> s.copy(current = s.current?.copy(subtitle = null)) }
            return
        }
        val uri = bridge.register('s', subtitle.url, current)
        handle.commandAsyncWithReply(REPLY_SUB_ADD, "sub-add", uri, "select")
    }

    // --- RenderHost ---

    /** Render thread: never calls mpv itself (§3.5), posts to the engine thread. */
    private fun onRendererChanged(renderer: MpvRenderer?, path: RenderPath?) {
        _diagnostics.update { it.copy(renderPath = path) }
        if (renderer == null || path == null) return
        // A renderer reporting a second path switched GL → software at runtime: mpv dropped its VO with the old
        // render context, so the video track has to be re-initialised on the new one.
        val switched = synchronized(lock) { !pathReported.add(renderer) }
        post {
            // §3.2: path A decodes with `auto-safe`, path B (incl. every fallback to it) with `auto-copy-safe`.
            MpvOptions.hwdecFor(profile, path)?.let { handle.setProperty("hwdec", it) }
            if (synchronized(lock) { item != null && !released }) {
                // mpv deselected the track when the old context went away while `vid` stayed `auto`: cycle it.
                if (switched) handle.setProperty("vid", "no")
                // vo=libmpv needs a render context: video was loaded disabled (vid=no) while no surface existed.
                handle.setProperty("vid", "auto")
            }
        }
    }

    /**
     * Called by VideoSurface when it leaves composition (AC-29): returns at once; the engine thread disables video
     * and frees the render context, and playback continues without video.
     */
    internal fun detachRenderer(renderer: MpvRenderer) {
        val last = synchronized(lock) { renderers.remove(renderer) && renderers.isEmpty() }
        post {
            if (last && !released) handle.command("set", "vid", "no")
            renderer.close()
        }
        // Released (engine shut down, the post above was dropped): only ask; handle.destroy() waits for the free.
        if (engine.isShutdown) renderer.requestClose()
    }

    /** Creates a tracked renderer (VideoSurface, or headless in tests); all are closed before the handle dies. */
    internal fun attachRenderer(onFrame: () -> Unit = {}): MpvRenderer {
        lateinit var created: MpvRenderer
        synchronized(lock) {
            check(!released) { "PlayerController was released" }
            created = MpvRenderer(
                handle = handle,
                mode = renderMode,
                glFactory = glContextFactory,
                onPath = { path -> onRendererChanged(created.takeIf { path != null }, path) },
                onFrame = onFrame,
                videoSize = { videoSize },
            )
            renderers += created
        }
        return created
    }

    // --- mpv events (event thread) ---

    private fun onEvent(event: MpvEvent) {
        when (event.eventId) {
            MpvLib.EVENT_PROPERTY_CHANGE -> event.data?.let { onProperty(MpvEventProperty(it)) }
            MpvLib.EVENT_FILE_LOADED -> onFileLoaded()
            MpvLib.EVENT_PLAYBACK_RESTART -> onPlaybackRestart()
            MpvLib.EVENT_END_FILE -> event.data?.let { onEndFile(MpvEventEndFile(it)) }
            MpvLib.EVENT_VIDEO_RECONFIG -> videoSize = handle.getLong("dwidth")?.let { w ->
                handle.getLong("dheight")?.let { h -> w.toInt() to h.toInt() }
            }
            MpvLib.EVENT_COMMAND_REPLY -> onCommandReply(event)
            else -> Unit
        }
    }

    private fun onCommandReply(event: MpvEvent) {
        if (event.error < 0) return
        when (event.replyUserdata) {
            REPLY_AUDIO_ADD -> {
                val id = handle.getLong("aid")
                pendingAudioRemove?.takeIf { it != id }?.let { handle.commandAsync("audio-remove", it.toString()) }
                pendingAudioRemove = null
                synchronized(lock) { audioMpvId = id }
                val track = synchronized(lock) { selection?.audio?.audioTrackId }
                _state.update { s -> s.copy(current = s.current?.copy(audioTrack = track)) }
            }
            REPLY_SUB_ADD -> {
                val id = synchronized(lock) { selection?.subtitle?.subtitleId }
                _state.update { s -> s.copy(current = s.current?.copy(subtitle = id)) }
            }
        }
    }

    private fun onFileLoaded() {
        val (selected, live) = synchronized(lock) { (selection ?: return) to (item?.isLive == true) }
        val duration = handle.getDouble("duration")?.takeIf { it > 0 }?.seconds
        if (!live) {
            synchronized(lock) { audioMpvId = handle.getLong("aid") }
            val first = synchronized(lock) { selected.video.getOrNull(videoIndex) ?: selected.video.first() }
            val wasReloading = synchronized(lock) { reloading.also { reloading = false } }
            _state.update { it.copy(current = currentFormat(first, selected)) }
            // External subtitles belong to the loaded file: (re)add after every load/reload.
            if (selected.subtitle != null) applySubtitle(synchronized(lock) { item } ?: return, selected)
            if (wasReloading) Log.d(LogTag) { "video stream switched" }
        } else {
            _state.update { it.copy(current = liveFormat()) }
        }
        _progress.update { it.copy(duration = duration ?: it.duration) }
    }

    private fun currentFormat(video: VideoStream, selected: Selection) = CurrentFormat(
        codec = video.codec,
        width = video.width,
        height = video.height,
        frameRate = video.fps.toFloat(),
        isHdr = video.isHdr,
        decoder = decoderKind(),
        audioTrack = selected.audio?.audioTrackId,
        subtitle = null,
    )

    private fun liveFormat() = CurrentFormat(
        codec = null,
        width = handle.getLong("width")?.toInt() ?: 0,
        height = handle.getLong("height")?.toInt() ?: 0,
        frameRate = handle.getDouble("container-fps")?.toFloat(),
        isHdr = false,
        decoder = decoderKind(),
        audioTrack = null,
        subtitle = null,
    )

    private fun noActiveRenderer(): Boolean = synchronized(lock) { renderers.none { it.path != null } }

    private fun decoderKind(): DecoderKind = when (val hw = hwdecCurrent) {
        null, "" -> if (noActiveRenderer()) DecoderKind.Software else DecoderKind.Unknown
        "no" -> DecoderKind.Software
        else -> if (hw.isNotEmpty()) DecoderKind.Hardware else DecoderKind.Unknown
    }

    private fun onPlaybackRestart() {
        val target = synchronized(lock) { seekTarget }
        if (target != null) {
            val position = handle.getDouble("time-pos")?.seconds
            if (position == null || (position - target).absoluteValue < SEEK_TOLERANCE) {
                synchronized(lock) { seekTarget = null }
            }
        }
        if (synchronized(lock) { errorLatched }) return
        _state.update { s ->
            if (s.status == PlaybackStatus.Loading || s.status == PlaybackStatus.Buffering) {
                s.copy(status = PlaybackStatus.Ready)
            } else {
                s
            }
        }
    }

    private fun onEndFile(endFile: MpvEventEndFile) {
        if (endFile.reason != MpvLib.END_FILE_ERROR || synchronized(lock) { errorLatched || item == null }) return
        val error = when (endFile.error) {
            MpvLib.ERROR_LOADING_FAILED, MpvLib.ERROR_UNKNOWN_FORMAT, MpvLib.ERROR_NOTHING_TO_PLAY ->
                PlayerError.UnsupportedFormat(handle.lib.mpv_error_string(endFile.error))
            MpvLib.ERROR_UNSUPPORTED -> PlayerError.UnsupportedFormat("unsupported")
            else -> PlayerError.Decoder(handle.lib.mpv_error_string(endFile.error))
        }
        enterError(error)
    }

    /** Called inside mpv's stream callbacks, where libmpv must not be called: handled on the engine thread. */
    private fun onBridgeFailure(error: PlayerError) {
        post { if (synchronized(lock) { item != null }) enterError(error) }
    }

    /** Thread that last entered Error (tests: bridge failures must not call mpv from stream callbacks). */
    @Volatile
    internal var errorThread: String? = null

    private fun enterError(error: PlayerError) {
        synchronized(lock) {
            if (errorLatched) return
            errorLatched = true
        }
        Log.w(LogTag) { "playback error: ${error::class.simpleName} ${error.detail}" }
        errorThread = Thread.currentThread().name
        handle.commandAsync("set", "pause", "yes")
        // The position stays in `progress`: the caller re-resolves and reloads there (SourceExpired).
        _state.update { it.copy(status = PlaybackStatus.Error, error = error) }
    }

    @Suppress("CyclomaticComplexMethod") // one branch per observed property and format
    private fun onProperty(property: MpvEventProperty) {
        val data = property.data
        when (property.name) {
            "sub-text" -> {
                val text = data?.takeIf { property.format == MpvLib.FORMAT_STRING }
                    ?.getPointer(0)?.getString(0, "UTF-8")
                _cues.value = text?.takeIf { it.isNotBlank() }?.let { listOf(SubtitleCue(it)) } ?: emptyList()
            }
            "eof-reached" -> if (property.format == MpvLib.FORMAT_FLAG && data != null && data.getInt(0) != 0) onEof()
            "paused-for-cache" -> if (property.format == MpvLib.FORMAT_FLAG && data != null) {
                onCacheState(data.getInt(0) != 0)
            }
            "hwdec-current" -> {
                hwdecCurrent = if (property.format == MpvLib.FORMAT_STRING) data?.getPointer(0)?.getString(0) else null
                _diagnostics.update { it.copy(hwdec = hwdecCurrent) }
                _state.update { s -> s.copy(current = s.current?.copy(decoder = decoderKind())) }
            }
            "duration" -> if (property.format == MpvLib.FORMAT_DOUBLE && data != null) {
                val duration = data.getDouble(0).takeIf { it > 0 }?.seconds
                _progress.update { it.copy(duration = duration ?: it.duration) }
            }
        }
    }

    private fun onEof() {
        val videoId = synchronized(lock) {
            val busy = reloading || seekTarget != null
            val finished = errorLatched || endedEmitted
            if (finished || busy || item == null) return
            endedEmitted = true
            item?.videoId
        } ?: return
        _progress.update { p -> p.copy(position = p.duration ?: p.position) }
        _state.update { it.copy(status = PlaybackStatus.Ended) }
        _events.tryEmit(PlayerEvent.ItemEnded(videoId))
    }

    private fun onCacheState(buffering: Boolean) {
        if (synchronized(lock) { errorLatched || item == null }) return
        _state.update { s ->
            when {
                buffering && s.status == PlaybackStatus.Ready -> s.copy(status = PlaybackStatus.Buffering)
                !buffering && s.status == PlaybackStatus.Buffering -> s.copy(status = PlaybackStatus.Ready)
                else -> s
            }
        }
        if (buffering) stepDownOnRebuffering()
    }

    /** §7 decision 7: > 3 rebuffers within 60 s → next candidate of `Selection.video`, preferences unchanged. */
    private fun stepDownOnRebuffering() {
        val now = System.nanoTime()
        stepDown(now)
    }

    /** Internal for the AC-14 step-down test; otherwise only called from [stepDownOnRebuffering]. */
    internal fun stepDown(now: Long = System.nanoTime(), force: Boolean = false) {
        val stepDown = synchronized(lock) {
            if (force) repeat(MAX_REBUFFERS) { rebuffers.addLast(now) }
            rebuffers.addLast(now)
            while (rebuffers.isNotEmpty() && now - rebuffers.first() > REBUFFER_WINDOW_NS) rebuffers.removeFirst()
            val candidates = selection?.video?.size ?: 0
            if (rebuffers.size > MAX_REBUFFERS && videoIndex + 1 < candidates) {
                videoIndex++
                reloading = true
                rebuffers.clear()
                true
            } else {
                false
            }
        }
        if (stepDown) {
            scope.launch {
                loadVod(_progress.value.position, _state.value.playWhenReady, _state.value.speed, newAudio = false)
            }
        }
    }

    // --- progress ---

    private fun startTicker() {
        synchronized(lock) {
            ticker?.cancel()
            ticker = scope.launch {
                while (isActive) {
                    tick()
                    delay(TICK)
                }
            }
        }
    }

    private fun tick() {
        val pending = synchronized(lock) { seekTarget != null || reloading || errorLatched || endedEmitted }
        val status = _state.value.status
        if (!pending && (status == PlaybackStatus.Ready || status == PlaybackStatus.Buffering)) {
            val position = handle.getDouble("time-pos")?.seconds
            val cache = handle.getDouble("demuxer-cache-time")?.seconds
            if (position != null) {
                _progress.update { p ->
                    val clamped = p.duration?.let { position.coerceAtMost(it) } ?: position
                    p.copy(position = clamped, bufferedPosition = cache ?: p.bufferedPosition)
                }
            } else {
                _progress.update { it.copy() }
            }
        }
        val drops = (handle.getLong("frame-drop-count") ?: 0) + (handle.getLong("decoder-frame-drop-count") ?: 0)
        val fps = synchronized(lock) { renderers.firstOrNull()?.renderFps }
        _diagnostics.update { it.copy(droppedFrames = drops, renderFps = fps) }
    }

    private fun checkAlive() {
        check(!released) { "PlayerController was released" }
    }

    private companion object {
        val OBSERVED = listOf(
            "sub-text" to MpvLib.FORMAT_STRING,
            "eof-reached" to MpvLib.FORMAT_FLAG,
            "paused-for-cache" to MpvLib.FORMAT_FLAG,
            "hwdec-current" to MpvLib.FORMAT_STRING,
            "duration" to MpvLib.FORMAT_DOUBLE,
        )
        const val MIN_SPEED = 0.25f
        const val MAX_SPEED = 4.0f
        const val EVENT_BUFFER = 64
        const val VOLUME_SCALE = 100f
        const val MAX_REBUFFERS = 3
        const val REBUFFER_WINDOW_NS = 60_000_000_000L
        const val RELEASE_TIMEOUT_MS = 10_000L
        const val REPLY_AUDIO_ADD = 1L
        const val REPLY_SUB_ADD = 2L
        val TICK = 200.milliseconds
        val SEEK_TOLERANCE = 1.seconds

        fun seconds(d: Duration): String = String.format(Locale.ROOT, "%.3f", d.toDouble(DurationUnit.SECONDS))

        fun volumeString(volume: Float): String = String.format(Locale.ROOT, "%.1f", volume * VOLUME_SCALE)
    }
}
