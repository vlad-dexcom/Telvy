package tv.telvy.player.testing

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import tv.telvy.player.api.AudioPreference
import tv.telvy.player.api.AvailableTracks
import tv.telvy.player.api.CodecPreference
import tv.telvy.player.api.CurrentFormat
import tv.telvy.player.api.DecoderCapabilities
import tv.telvy.player.api.DecoderKind
import tv.telvy.player.api.DecoderSupport
import tv.telvy.player.api.PlaybackItem
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackProgress
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.PlayerError
import tv.telvy.player.api.PlayerEvent
import tv.telvy.player.api.PlayerState
import tv.telvy.player.api.RequestHeaderPolicy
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
import kotlin.time.Duration.Companion.minutes

/** A media request an engine issued: the URL and the headers it sent. toString() never prints URLs or values. */
public data class RecordedRequest(val url: String, val headers: Map<String, String>) {
    override fun toString(): String = "RecordedRequest(url=[URL], headers=${headers.keys})"
}

/**
 * Scriptable in-memory [PlayerController]; uses [StreamSelector] like a real engine.
 *
 * `load` enters Loading and "requests" the selected streams and subtitle (see [requests]); [becomeReady] completes it.
 * With a [scheduler], position advances with virtual time while playing (every 250 ms) and the item ends at its
 * duration (VOD default 10 minutes, see [setDuration]; live has none). Pause or release a playing live item before a
 * test ends, otherwise `runTest` keeps advancing virtual time.
 */
@Suppress("TooManyFunctions")
public class FakePlayerController(
    private val decoders: DecoderCapabilities = FakeDecoderCapabilities(),
    scheduler: TestCoroutineScheduler? = null,
) : PlayerController {
    private val stateFlow = MutableStateFlow(PlayerState.Initial)
    private val progressFlow = MutableStateFlow(PlaybackProgress(Duration.ZERO, Duration.ZERO, null))
    private val eventsFlow = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = EVENT_BUFFER)
    private val cuesFlow = MutableStateFlow<List<SubtitleCue>>(emptyList())
    private val log = mutableListOf<String>()
    private val requestLog = mutableListOf<RecordedRequest>()
    private val scope: CoroutineScope? = scheduler?.let { CoroutineScope(SupervisorJob() + StandardTestDispatcher(it)) }
    private var ticker: Job? = null

    private var item: PlaybackItem? = null
    private var selection: Selection? = null
    private var configuredDuration: Duration? = DEFAULT_DURATION
    private var released = false

    override val state: StateFlow<PlayerState> = stateFlow.asStateFlow()
    override val progress: StateFlow<PlaybackProgress> = progressFlow.asStateFlow()
    override val events: SharedFlow<PlayerEvent> = eventsFlow.asSharedFlow()
    override val cues: StateFlow<List<SubtitleCue>> = cuesFlow.asStateFlow()

    /** Recorded command log, e.g. `load(dQw4w9WgXcQ)`, `play`, `seekTo(10s, User)`. */
    public val commands: List<String> get() = log.toList()

    /** Media requests "issued" so far, with headers from [RequestHeaderPolicy]. */
    public val requests: List<RecordedRequest> get() = requestLog.toList()

    override fun load(
        item: PlaybackItem,
        preferences: PlaybackPreferences,
        startPosition: Duration,
        playWhenReady: Boolean,
    ) {
        command("load(${item.videoId})")
        this.item = item
        val base = stateFlow.value.copy(
            videoId = item.videoId,
            isLive = item.isLive,
            speed = preferences.speed,
            playWhenReady = playWhenReady,
            preferences = preferences,
            current = null,
            error = null,
        )
        progressFlow.value = PlaybackProgress(startPosition.coerceAtLeast(Duration.ZERO), Duration.ZERO, null)
        when (val result = StreamSelector.select(item, preferences, decoders)) {
            is SelectionResult.Success -> {
                selection = result.selection
                stateFlow.value = base.copy(status = PlaybackStatus.Loading, tracks = result.selection.tracks)
                requestStreams(item, result.selection)
            }
            else -> {
                selection = null
                stateFlow.value = base.copy(
                    status = PlaybackStatus.Error,
                    tracks = AvailableTracks.Empty,
                    error = PlayerError.UnsupportedFormat("No playable stream: $result"),
                )
            }
        }
    }

    override fun play() {
        command("play")
        stateFlow.value = stateFlow.value.copy(playWhenReady = true)
    }

    override fun pause() {
        command("pause")
        stateFlow.value = stateFlow.value.copy(playWhenReady = false)
    }

    override fun seekTo(position: Duration, reason: SeekReason) {
        command("seekTo($position, $reason)")
        seek(position, reason)
    }

    override fun seekBy(offset: Duration) {
        command("seekBy($offset)")
        seek(progressFlow.value.position + offset, SeekReason.User)
    }

    override fun stop() {
        command("stop")
        reset()
    }

    override fun release() {
        if (released) return
        log += "release"
        reset()
        released = true
        scope?.cancel()
    }

    override fun setSpeed(speed: Float) {
        command("setSpeed($speed)")
        require(speed in MIN_SPEED..MAX_SPEED) { "Speed must be in $MIN_SPEED..$MAX_SPEED" }
        stateFlow.value = stateFlow.value.copy(
            speed = speed,
            preferences = stateFlow.value.preferences?.copy(speed = speed),
        )
    }

    override fun setVolume(volume: Float) {
        command("setVolume($volume)")
        require(volume in 0f..1f) { "Volume must be in 0..1" }
        stateFlow.value = stateFlow.value.copy(volume = volume)
    }

    override fun setVideoQuality(preference: VideoQualityPreference) {
        command("setVideoQuality($preference)")
        reselect { it.copy(quality = preference) }
    }

    override fun setCodecPreference(preference: CodecPreference) {
        command("setCodecPreference($preference)")
        reselect { it.copy(codec = preference) }
    }

    override fun setAudio(preference: AudioPreference) {
        command("setAudio($preference)")
        reselect { it.copy(audio = preference) }
    }

    override fun setSubtitles(preference: SubtitlePreference) {
        command("setSubtitles($preference)")
        reselect { it.copy(subtitles = preference) }
    }

    /** Loading/Buffering → Ready, reporting [current] (default: derived from the selection) and the duration. */
    public fun becomeReady(current: CurrentFormat? = null) {
        checkNotReleased()
        val format = current ?: selection?.let(::formatOf)
        stateFlow.value = stateFlow.value.copy(status = PlaybackStatus.Ready, current = format, error = null)
        progressFlow.value = progressFlow.value.copy(duration = reportedDuration())
        startTicker()
    }

    public fun emitBuffering() {
        checkNotReleased()
        stateFlow.value = stateFlow.value.copy(status = PlaybackStatus.Buffering)
    }

    /** Moves the position as normal playback would (no discontinuity event). */
    public fun advanceTo(position: Duration) {
        checkNotReleased()
        progressFlow.value = progressFlow.value.copy(position = clamp(position), bufferedPosition = clamp(position))
    }

    /** Reaches the end: Ended + [PlayerEvent.ItemEnded]. */
    public fun finish() {
        checkNotReleased()
        val id = stateFlow.value.videoId ?: return
        progressFlow.value.duration?.let {
            progressFlow.value = progressFlow.value.copy(position = it, bufferedPosition = it)
        }
        stateFlow.value = stateFlow.value.copy(status = PlaybackStatus.Ended)
        eventsFlow.tryEmit(PlayerEvent.ItemEnded(id))
    }

    public fun fail(error: PlayerError) {
        checkNotReleased()
        stateFlow.value = stateFlow.value.copy(status = PlaybackStatus.Error, error = error)
    }

    /** Media duration reported once ready; null = unknown (live). */
    public fun setDuration(duration: Duration?) {
        configuredDuration = duration
        if (stateFlow.value.status != PlaybackStatus.Idle) {
            progressFlow.value = progressFlow.value.copy(duration = reportedDuration())
        }
    }

    private fun reportedDuration(): Duration? = if (item?.isLive == true) null else configuredDuration

    private fun command(name: String) {
        checkNotReleased()
        log += name
    }

    private fun checkNotReleased() {
        check(!released) { "Player is released" }
    }

    /** The discontinuity is emitted before [progress] reflects the new position (spec §3.4 ordering). */
    private fun seek(position: Duration, reason: SeekReason) {
        val from = progressFlow.value.position
        val to = clamp(position)
        eventsFlow.tryEmit(PlayerEvent.PositionDiscontinuity(from, to, reason))
        progressFlow.value = progressFlow.value.copy(position = to)
        val d = progressFlow.value.duration
        if (stateFlow.value.status == PlaybackStatus.Ended && (d == null || to < d)) {
            stateFlow.value = stateFlow.value.copy(status = PlaybackStatus.Ready)
        }
    }

    private fun clamp(position: Duration): Duration {
        val upper = progressFlow.value.duration
        val lower = position.coerceAtLeast(Duration.ZERO)
        return if (upper != null) lower.coerceAtMost(upper) else lower
    }

    private fun reset() {
        item = null
        selection = null
        stateFlow.value = PlayerState.Initial.copy(speed = stateFlow.value.speed, volume = stateFlow.value.volume)
        progressFlow.value = PlaybackProgress(Duration.ZERO, Duration.ZERO, null)
        cuesFlow.value = emptyList()
    }

    private fun reselect(update: (PlaybackPreferences) -> PlaybackPreferences) {
        val current = item ?: return
        val prefs = update(stateFlow.value.preferences ?: return)
        when (val result = StreamSelector.select(current, prefs, decoders)) {
            is SelectionResult.Success -> {
                selection = result.selection
                val rendering = stateFlow.value.current != null
                stateFlow.value = stateFlow.value.copy(
                    preferences = prefs,
                    tracks = result.selection.tracks,
                    current = if (rendering) formatOf(result.selection) else null,
                )
                requestStreams(current, result.selection)
            }
            else -> stateFlow.value = stateFlow.value.copy(
                preferences = prefs,
                status = PlaybackStatus.Error,
                error = PlayerError.UnsupportedFormat("No playable stream: $result"),
            )
        }
    }

    private fun requestStreams(item: PlaybackItem, selection: Selection) {
        val urls = listOfNotNull(
            selection.video.firstOrNull()?.url,
            selection.audio?.url,
            item.streams.hlsUrl.takeIf { item.isLive },
            item.streams.dashUrl.takeIf { item.isLive && item.streams.hlsUrl == null },
            selection.subtitle?.url,
        )
        urls.forEach { requestLog += RecordedRequest(it, RequestHeaderPolicy.headersFor(item, it)) }
    }

    private fun formatOf(selection: Selection): CurrentFormat {
        val video = selection.video.firstOrNull()
        val support = video?.let { decoders.video(it.codec, it.width, it.height, it.fps, it.isHdr) }
        return CurrentFormat(
            codec = selection.codec,
            width = video?.width ?: 0,
            height = video?.height ?: 0,
            frameRate = video?.fps?.toFloat(),
            isHdr = video?.isHdr ?: false,
            decoder = when (support) {
                DecoderSupport.Hardware -> DecoderKind.Hardware
                DecoderSupport.Software -> DecoderKind.Software
                else -> DecoderKind.Unknown
            },
            audioTrack = selection.audio?.audioTrackId,
            subtitle = selection.subtitle?.subtitleId,
        )
    }

    private fun startTicker() {
        val scope = scope ?: return
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (true) {
                stateFlow.first { it.isPlaying }
                delay(TICK)
                val s = stateFlow.value
                if (!s.isPlaying) continue
                val next = progressFlow.value.position + TICK * s.speed.toDouble()
                val d = progressFlow.value.duration
                if (d != null && next >= d) finish() else advanceTo(next)
            }
        }
    }

    private companion object {
        val DEFAULT_DURATION: Duration = 10.minutes
        val TICK: Duration = 250.milliseconds
        const val EVENT_BUFFER = 64
        const val MIN_SPEED = 0.25f
        const val MAX_SPEED = 4.0f
    }
}
