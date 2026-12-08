@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class) // Telvy pins one Media3 version

package tv.telvy.player.media3

import android.annotation.SuppressLint
import android.content.Context
import android.media.MediaCodecInfo
import android.os.Looper
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.ui.unit.IntSize
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.Clock
import androidx.media3.common.util.HandlerWrapper
import androidx.media3.common.util.Log
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Call
import tv.telvy.core.model.VideoCodec
import tv.telvy.player.api.AudioPreference
import tv.telvy.player.api.AvailableTracks
import tv.telvy.player.api.CodecPreference
import tv.telvy.player.api.CurrentFormat
import tv.telvy.player.api.DecoderCapabilities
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
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** Test seams of [Media3PlayerController]; production uses the defaults. */
internal class Media3Hooks(
    val clock: Clock = Clock.DEFAULT,
    val playbackLooper: Looper? = null,
    val recorder: RequestRecorder? = null,
    val onManifest: ((String) -> Unit)? = null,
    val codecInfos: () -> List<MediaCodecInfo> = ::platformDecoders,
    val selector: (PlaybackItem, PlaybackPreferences, DecoderCapabilities) -> SelectionResult = StreamSelector::select,
)

/**
 * ExoPlayer-backed [PlayerController]. Must be created, used and released on the main thread
 * (player-api §7 decision 8); any command from another thread throws IllegalStateException.
 *
 * [callFactory] must be the hardened media client from :core:network (`createMediaOkHttpClient()`); it is the only
 * transport used for media, manifests, subtitles and session artwork. [decoders] is normally
 * [MediaCodecDecoderCapabilities].
 */
@Suppress("TooManyFunctions") // the command surface is normative (player-api §3.4)
public class Media3PlayerController internal constructor(
    context: Context,
    upstream: HttpDataSource.Factory,
    private val decoders: DecoderCapabilities,
    config: Media3Config,
    private val hooks: Media3Hooks,
) : PlayerController {
    public constructor(
        context: Context,
        callFactory: Call.Factory,
        decoders: DecoderCapabilities,
        config: Media3Config,
    ) : this(context, OkHttpDataSource.Factory(callFactory), decoders, config, Media3Hooks())

    private val stateFlow = MutableStateFlow(PlayerState.Initial)
    private val progressFlow = MutableStateFlow(PlaybackProgress(Duration.ZERO, Duration.ZERO, null))
    private val eventsFlow = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = EVENT_BUFFER)
    private val cuesFlow = MutableStateFlow<List<SubtitleCue>>(emptyList())
    private val videoSizeFlow = MutableStateFlow(IntSize.Zero)

    override val state: StateFlow<PlayerState> = stateFlow.asStateFlow()
    override val progress: StateFlow<PlaybackProgress> = progressFlow.asStateFlow()
    override val events: SharedFlow<PlayerEvent> = eventsFlow.asSharedFlow()
    override val cues: StateFlow<List<SubtitleCue>> = cuesFlow.asStateFlow()

    /** Display size of the video (pixel aspect applied); zero until known. Used by the surface and PiP. */
    internal val videoSize: StateFlow<IntSize> = videoSizeFlow.asStateFlow()

    private var item: PlaybackItem? = null
    private var preferences: PlaybackPreferences? = null
    private var selection: Selection? = null
    private var error: PlayerError? = null
    private var streamHosts: Set<String> = emptySet()
    private var readyOnce = false
    private var endedEmitted = false
    private var ownSeek = false
    private var lastSeekTarget: Duration? = null

    /** Kind of the initialized video decoder, classified once per decoder initialization. */
    private var videoDecoderKind: DecoderKind = DecoderKind.Unknown
    private var released = false

    /** The attached video view; its keepScreenOn follows [PlayerState.keepsScreenOn] (no screensaver while playing). */
    private var surfaceView: SurfaceView? = null

    /**
     * Decoders released because the video surface went away (activity stopped: TV standby, app in background); the
     * item, position and selection are kept and the player is prepared again when a surface returns or on [play].
     */
    private var parked = false
    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) = unpark()

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

        override fun surfaceDestroyed(holder: SurfaceHolder) = park()
    }
    private val recovery = DecoderRecovery()
    private val sessions = mutableListOf<AutoCloseable>()
    private val releaseListeners = mutableListOf<() -> Unit>()

    /** The media transport (spec §3.6), also used for session artwork and the duration probe. */
    internal val dataSourceFactory: StreamDataSource.Factory =
        StreamDataSource.Factory(upstream, { item }, hooks.recorder)
    private val sources = MediaSources(dataSourceFactory, hooks.onManifest)

    // MPD duration of the loaded item, probed once from its audio index (see probeDuration).
    private var mpdDuration: Duration? = null
    private var durationProbed = false
    private var probeGeneration = 0
    private var pendingStart = Duration.ZERO
    private val probeExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var probeTask: java.util.concurrent.Future<*>? = null

    /** The source most recently handed to ExoPlayer (AC-3…AC-6 assertions). */
    internal var lastSource: androidx.media3.exoplayer.source.MediaSource? = null
        private set

    /** A duration probe is running (tests wait for its I/O). */
    @Volatile internal var isProbing: Boolean = false
        private set

    internal val exoPlayer: ExoPlayer
    private val progressHandler: HandlerWrapper
    private val mainHandler: HandlerWrapper

    init {
        checkMainThread()
        Log.setLogLevel(if (config.verboseLogging) Log.LOG_LEVEL_ALL else Log.LOG_LEVEL_OFF)
        val builder = ExoPlayer.Builder(context, createRenderersFactory(context, config))
            .withTestClock(hooks.clock)
            .setLooper(Looper.getMainLooper())
            .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
        hooks.playbackLooper?.let { builder.setPlaybackLooper(it) }
        exoPlayer = builder.build()
        exoPlayer.addListener(PlayerListener())
        exoPlayer.addAnalyticsListener(DecoderListener())
        progressHandler = hooks.clock.createHandler(Looper.getMainLooper(), null)
        mainHandler = hooks.clock.createHandler(Looper.getMainLooper(), null)
    }

    override fun load(
        item: PlaybackItem,
        preferences: PlaybackPreferences,
        startPosition: Duration,
        playWhenReady: Boolean,
    ) {
        checkUsable()
        this.item = item
        this.preferences = preferences
        streamHosts = item.streamHosts()
        error = null
        readyOnce = false
        endedEmitted = false
        videoDecoderKind = DecoderKind.Unknown
        recovery.reset()
        // StreamInfo.duration (youtube-newpipe) is the MPD duration; only without it is the audio index probed.
        mpdDuration = item.streams.duration?.takeIf { it.isPositive() && it.isFinite() }
        durationProbed = mpdDuration != null
        lastSeekTarget = null
        cuesFlow.value = emptyList()
        exoPlayer.playbackParameters = PlaybackParameters(preferences.speed, 1f)
        exoPlayer.playWhenReady = playWhenReady
        val start = startPosition.coerceAtLeast(Duration.ZERO)
        progressFlow.value = PlaybackProgress(start, Duration.ZERO, null)
        prepare(start)
        publish()
    }

    override fun play() {
        checkUsable()
        unpark()
        exoPlayer.play()
        publish()
    }

    override fun pause() {
        checkUsable()
        exoPlayer.pause()
        publish()
    }

    override fun seekTo(position: Duration, reason: SeekReason) {
        checkUsable()
        if (item == null) return
        val from = positionNow()
        val durationMs = exoPlayer.duration
        val target = if (exoPlayer.isCurrentMediaItemLive) {
            if (durationMs == C.TIME_UNSET || position < Duration.ZERO || position > durationMs.milliseconds) return
            position
        } else {
            val upper = if (durationMs == C.TIME_UNSET) Duration.INFINITE else durationMs.milliseconds
            position.coerceIn(Duration.ZERO, upper)
        }
        eventsFlow.tryEmit(PlayerEvent.PositionDiscontinuity(from, target, reason))
        if (isProbing) pendingStart = target
        ownSeek = true
        try {
            exoPlayer.seekTo(target.inWholeMilliseconds)
        } finally {
            ownSeek = false
        }
        lastSeekTarget = target
        publish()
        publishProgress()
    }

    override fun seekBy(offset: Duration) {
        checkUsable()
        seekTo(positionNow() + offset, SeekReason.User)
    }

    /**
     * Current position; right after a seek this is the seek target even where ExoPlayer reports it 1 ms off
     * (a seek to the very end of a window is held just before it).
     */
    private fun positionNow(): Duration {
        // While probing ExoPlayer has no source (position 0); the position to start at is pendingStart.
        val reported = if (isProbing) pendingStart else exoPlayer.currentPosition.coerceAtLeast(0).milliseconds
        val target = lastSeekTarget
        val atTarget = !isProbing && target != null && (reported - target).absoluteValue <= SEEK_TOLERANCE
        if (!atTarget) lastSeekTarget = null
        return if (atTarget) checkNotNull(target) else reported
    }

    override fun stop() {
        checkUsable()
        clearItem()
        publish()
    }

    override fun release() {
        checkMainThread()
        if (released) return
        clearItem()
        released = true
        progressHandler.removeCallbacksAndMessages(null)
        mainHandler.removeCallbacksAndMessages(null)
        probeExecutor.shutdownNow()
        publish()
        // publish() let the screen sleep; dropping the view no longer depends on onRelease's clearVideoSurfaceView.
        surfaceView = null
        sessions.toList().forEach { it.close() }
        sessions.clear()
        releaseListeners.toList().forEach { it() }
        releaseListeners.clear()
        exoPlayer.release()
    }

    override fun setSpeed(speed: Float) {
        checkUsable()
        require(speed in MIN_SPEED..MAX_SPEED) { "Speed must be in $MIN_SPEED..$MAX_SPEED" }
        exoPlayer.playbackParameters = PlaybackParameters(speed, 1f)
        preferences = preferences?.copy(speed = speed)
        publish()
    }

    override fun setVolume(volume: Float) {
        checkUsable()
        require(volume in 0f..1f) { "Volume must be in 0..1" }
        exoPlayer.volume = volume
        publish()
    }

    override fun setVideoQuality(preference: VideoQualityPreference) {
        reselect { it.copy(quality = preference) }
    }

    override fun setCodecPreference(preference: CodecPreference) {
        reselect { it.copy(codec = preference) }
    }

    override fun setAudio(preference: AudioPreference) {
        reselect { it.copy(audio = preference) }
    }

    override fun setSubtitles(preference: SubtitlePreference) {
        reselect { it.copy(subtitles = preference) }
    }

    internal fun setVideoSurfaceView(view: SurfaceView) {
        checkMainThread()
        if (released) return
        exoPlayer.setVideoSurfaceView(view)
        surfaceView?.takeIf { it !== view }?.let {
            it.keepScreenOn = false
            it.holder.removeCallback(surfaceCallback)
        }
        surfaceView = view
        view.holder.addCallback(surfaceCallback)
        view.keepScreenOn = stateFlow.value.keepsScreenOn
    }

    internal fun clearVideoSurfaceView(view: SurfaceView) {
        checkMainThread()
        view.keepScreenOn = false
        view.holder.removeCallback(surfaceCallback)
        if (surfaceView === view) surfaceView = null
        if (!released) exoPlayer.clearVideoSurfaceView(view)
    }

    /** A session/helper released together with this controller (AC-22). */
    internal fun attach(closeable: AutoCloseable) {
        checkUsable()
        sessions += closeable
    }

    internal fun detach(closeable: AutoCloseable) {
        sessions -= closeable
    }

    internal fun addReleaseListener(listener: () -> Unit) {
        releaseListeners += listener
    }

    internal val currentItem: PlaybackItem? get() = item

    internal val isReleased: Boolean get() = released

    /** Stream hosts of the loaded item (for tests and error mapping). */
    internal fun currentStreamHosts(): Set<String> = streamHosts

    private fun reselect(update: (PlaybackPreferences) -> PlaybackPreferences) {
        checkUsable()
        val current = preferences ?: return
        val updated = update(current)
        preferences = updated
        if (item == null) return
        error = null
        // The rebuilt source re-emits whatever cue is active; a removed subtitle must disappear at once.
        cuesFlow.value = emptyList()
        prepare(positionNow())
        publish()
    }

    /** Runs [StreamSelector] and (re)builds the source at [position], keeping playWhenReady (spec §3.1). */
    private fun prepare(position: Duration) {
        val item = checkNotNull(item)
        val prefs = checkNotNull(preferences)
        cancelProbe()
        parked = false
        when (val result = hooks.selector(item, prefs, recovery.decoders(decoders))) {
            is SelectionResult.Success -> {
                val selection = result.selection
                this.selection = selection
                if (!item.isLive && selection.hasSegmentRanges() && !durationProbed) {
                    startProbe(checkNotNull(selection.audio), position)
                    return
                }
                val source = sources.create(item, selection, mediaItem(item), mpdDuration)
                lastSource = source
                exoPlayer.setMediaSource(source, position.inWholeMilliseconds)
                exoPlayer.prepare()
            }
            else -> {
                selection = null
                exoPlayer.stop()
                exoPlayer.clearMediaItems()
                error = PlayerError.UnsupportedFormat("No playable stream: $result")
            }
        }
    }

    /**
     * The video surface was destroyed (the activity stopped, e.g. TV standby): pause and release every decoder.
     * Hardware decoders kept across a TV's suspend can fail on resume; on a Philips/MediaTek TV, decoding again after
     * DDR standby panicked the kernel (`miup_hit_panic`) and rebooted the TV. Position, item and selection are kept.
     */
    private fun park() {
        if (!canPark()) return
        exoPlayer.pause()
        exoPlayer.stop()
        parked = true
        publish()
    }

    /** A loaded item that may hold decoders: not released, parked, probing (no source yet), failed, idle or ended. */
    private fun canPark(): Boolean {
        val active = exoPlayer.playbackState.let { it != Player.STATE_IDLE && it != Player.STATE_ENDED }
        return !released && !parked && item != null && active && !isProbing && error == null
    }

    /** Prepares a [park]ed item again at its position, keeping the pause; the decoders are created anew. */
    private fun unpark() {
        if (released || !parked) return
        parked = false
        exoPlayer.prepare()
        publish()
    }

    /** Probes the MPD duration off the main thread, then prepares at [position] (or where the user seeked). */
    private fun startProbe(audio: tv.telvy.core.model.AudioStream, position: Duration) {
        val generation = probeGeneration
        isProbing = true
        pendingStart = position
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        probeTask = probeExecutor.submit {
            val duration = runCatching { probeDuration(dataSourceFactory, audio) }.getOrNull()
            mainHandler.post {
                if (released || generation != probeGeneration || item == null) return@post
                mpdDuration = duration
                durationProbed = true
                prepare(pendingStart)
                publish()
            }
        }
    }

    /** Invalidates and interrupts a running probe (load/stop/release/re-selection), freeing the probe thread. */
    private fun cancelProbe() {
        probeGeneration++
        isProbing = false
        probeTask?.cancel(true)
        probeTask = null
    }

    /**
     * `prepare` from a MediaSession controller (e.g. Media3's play-button handling on an idle player): retries the
     * current item at the current position through the normal selection path. No-op without an item, while the
     * duration probe runs, or when the player is already prepared.
     */
    internal fun prepareFromSession() {
        checkUsable()
        val needsPrepare = exoPlayer.playbackState == Player.STATE_IDLE || error != null
        if (item == null || isProbing || !needsPrepare) return
        error = null
        prepare(positionNow())
        publish()
    }

    /**
     * Spec §3.1 "Decoder recovery": a failed video decoder is retried once per codec at the current position, then
     * the codec is excluded and the selection runs again. Live items are never recovered. False
     * (→ [PlayerError.Decoder]) when nothing is left.
     */
    private fun recoverFromDecoderFailure(error: PlaybackException): Boolean {
        val item = item?.takeIf { !it.isLive && error.isVideoDecoderFailure() }
        val prefs = preferences
        val codec = selection?.codec
        if (item == null || prefs == null || codec == null) return false
        val action = recovery.onFailure(codec)
        val playable = action == DecoderRecovery.Action.Retry ||
            action == DecoderRecovery.Action.Exclude &&
            hooks.selector(item, prefs, recovery.decoders(decoders)) is SelectionResult.Success
        if (playable) {
            Log.w(TAG, "Video decoder failed (${error.errorCodeName}, $codec): $action")
            prepare(positionNow())
            publish()
        }
        return playable
    }

    private fun mediaItem(item: PlaybackItem): MediaItem = MediaItem.Builder()
        .setMediaId(item.videoId.value)
        .setMediaMetadata(
            androidx.media3.common.MediaMetadata.Builder()
                .setTitle(item.metadata.title)
                .setArtist(item.metadata.artist)
                .setArtworkUri(item.metadata.artworkUrl?.let(android.net.Uri::parse))
                .build(),
        )
        .build()

    private fun clearItem() {
        parked = false
        lastSeekTarget = null
        cancelProbe()
        item = null
        preferences = null
        selection = null
        error = null
        recovery.reset()
        streamHosts = emptySet()
        readyOnce = false
        videoDecoderKind = DecoderKind.Unknown
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        cuesFlow.value = emptyList()
        videoSizeFlow.value = IntSize.Zero
        progressFlow.value = PlaybackProgress(Duration.ZERO, Duration.ZERO, null)
    }

    private fun status(): PlaybackStatus = when {
        item == null -> PlaybackStatus.Idle
        error != null -> PlaybackStatus.Error
        else -> when (exoPlayer.playbackState) {
            Player.STATE_READY -> PlaybackStatus.Ready
            Player.STATE_ENDED -> PlaybackStatus.Ended
            Player.STATE_BUFFERING -> if (readyOnce) PlaybackStatus.Buffering else PlaybackStatus.Loading
            else -> PlaybackStatus.Loading
        }
    }

    private fun publish() {
        val item = item
        val status = status()
        if (status == PlaybackStatus.Ready) readyOnce = true
        stateFlow.value = PlayerState(
            status = status,
            playWhenReady = item != null && exoPlayer.playWhenReady,
            videoId = item?.videoId,
            isLive = item?.isLive ?: false,
            speed = exoPlayer.playbackParameters.speed,
            volume = exoPlayer.volume,
            preferences = preferences,
            tracks = selection?.tracks ?: AvailableTracks.Empty,
            current = if (item == null) null else currentFormat(),
            error = error,
        )
        surfaceView?.keepScreenOn = !released && stateFlow.value.keepsScreenOn
        if (status == PlaybackStatus.Ended && !endedEmitted && item != null) {
            endedEmitted = true
            eventsFlow.tryEmit(PlayerEvent.ItemEnded(item.videoId))
        } else if (status != PlaybackStatus.Ended) {
            endedEmitted = false
        }
        scheduleProgress()
    }

    private fun currentFormat(): CurrentFormat? {
        val format = exoPlayer.videoFormat ?: return null
        // Until the renderer reports a size (it needs a surface), the selected format's size stands in.
        if (videoSizeFlow.value == IntSize.Zero && format.width > 0 && format.height > 0) {
            videoSizeFlow.value = IntSize((format.width * format.pixelWidthHeightRatio).toInt(), format.height)
        }
        val selection = selection
        return CurrentFormat(
            codec = format.videoCodec(),
            width = format.width,
            height = format.height,
            frameRate = format.frameRate.takeIf { it > 0f },
            isHdr = format.isHdr(),
            decoder = videoDecoderKind,
            audioTrack = selection?.audio?.audioTrackId,
            subtitle = selection?.subtitle?.subtitleId,
        )
    }

    private fun publishProgress() {
        if (item == null) return
        val duration = exoPlayer.duration
        progressFlow.value = PlaybackProgress(
            position = positionNow(),
            bufferedPosition = exoPlayer.bufferedPosition.coerceAtLeast(0).milliseconds,
            duration = duration.takeUnless { it == C.TIME_UNSET || exoPlayer.isCurrentMediaItemLive }?.milliseconds,
        )
    }

    private fun scheduleProgress() {
        progressHandler.removeCallbacksAndMessages(null)
        if (!released && item != null && exoPlayer.isPlaying) {
            progressHandler.postDelayed(::onProgressTick, PROGRESS_INTERVAL_MS)
        }
    }

    private fun onProgressTick() {
        publishProgress()
        scheduleProgress()
    }

    private fun checkMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Media3PlayerController must be used on the main thread" }
    }

    private fun checkUsable() {
        checkMainThread()
        check(!released) { "Media3PlayerController was released" }
    }

    private inner class PlayerListener : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (released) return
            publish()
            publishProgress()
        }

        override fun onPlayerError(error: PlaybackException) {
            if (released || item == null) return
            if (recoverFromDecoderFailure(error)) return
            this@Media3PlayerController.error = error.toPlayerError(streamHosts)
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            val external = !released && !ownSeek && item != null
            if (!external || reason != Player.DISCONTINUITY_REASON_SEEK) return
            eventsFlow.tryEmit(
                PlayerEvent.PositionDiscontinuity(
                    oldPosition.positionMs.milliseconds,
                    newPosition.positionMs.milliseconds,
                    SeekReason.User,
                ),
            )
        }

        override fun onCues(cueGroup: CueGroup) {
            if (released) return
            cuesFlow.value = cueGroup.cues.mapNotNull { cue ->
                cue.text?.toString()?.takeIf { it.isNotBlank() }?.let(::SubtitleCue)
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width == 0 || videoSize.height == 0) return
            val width = (videoSize.width * videoSize.pixelWidthHeightRatio).toInt()
            videoSizeFlow.value = IntSize(width, videoSize.height)
        }
    }

    private inner class DecoderListener : AnalyticsListener {
        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            videoDecoderKind = DecoderClassifier.kindOf(decoderName, hooks.codecInfos)
        }
    }

    private companion object {
        const val TAG = "Media3Player"
        const val EVENT_BUFFER = 64
        const val PROGRESS_INTERVAL_MS = 250L
        const val MIN_SPEED = 0.25f
        const val MAX_SPEED = 4.0f
        val SEEK_TOLERANCE = 1.milliseconds
    }
}

/** Media3's FakeClock in host tests (spec §7 decision 9); production keeps the builder's default clock. */
@SuppressLint("VisibleForTests")
private fun ExoPlayer.Builder.withTestClock(clock: Clock): ExoPlayer.Builder =
    if (clock === Clock.DEFAULT) this else setClock(clock)

/** No extension decoders, decoder fallback on, TV renderer guard installed (spec §3.1 "Renderers"). */
internal fun createRenderersFactory(context: Context, config: Media3Config): DefaultRenderersFactory =
    DefaultRenderersFactory(context)
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
        .setEnableDecoderFallback(true)
        .setMediaCodecSelector(TelvyMediaCodecSelector(config.isTv))

internal fun Format.videoCodec(): VideoCodec? = when (sampleMimeType) {
    MimeTypes.VIDEO_AV1 -> VideoCodec.AV1
    MimeTypes.VIDEO_VP9 -> VideoCodec.VP9
    MimeTypes.VIDEO_H264 -> VideoCodec.H264
    else -> null
}

internal fun Format.isHdr(): Boolean =
    colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 || colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG
