package tv.telvy.player.mpv

import io.ktor.client.HttpClient
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.model.VideoCodec
import tv.telvy.core.network.NetworkConfig
import tv.telvy.player.api.AudioPreference
import tv.telvy.player.api.CodecPreference
import tv.telvy.player.api.DecoderCapabilities
import tv.telvy.player.api.DecoderSupport
import tv.telvy.player.api.PlaybackItem
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackProgress
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.PlayerError
import tv.telvy.player.api.PlayerEvent
import tv.telvy.player.api.PlayerState
import tv.telvy.player.api.SeekReason
import tv.telvy.player.api.SubtitleCue
import tv.telvy.player.api.SubtitlePreference
import tv.telvy.player.api.VideoQualityPreference
import tv.telvy.player.api.ui.VideoSurfaceRenderer
import kotlin.time.Duration

/**
 * Koin bindings for `:app:shared` desktopMain (spec §3.1, §6.3): `MpvLoadResult` (single), and either the libmpv
 * engine or — when natives are unavailable — [UnavailablePlayerController], so the app still starts (AC-26).
 */
public val mpvPlayerModule: Module = module {
    single<MpvLoadResult> { MpvRuntime.load() }
    single<DecoderCapabilities> {
        when (val result = get<MpvLoadResult>()) {
            is MpvLoadResult.Loaded -> result.runtime.decoders
            is MpvLoadResult.Unavailable -> NoDecoderCapabilities
        }
    }
    factory<PlayerController> {
        when (val result = get<MpvLoadResult>()) {
            is MpvLoadResult.Loaded -> result.runtime.createController(
                httpClient = get<HttpClient>(),
                dispatchers = get<DispatcherProvider>(),
                renderMode = RenderMode.Auto,
                userAgent = getOrNull<NetworkConfig>()?.userAgent ?: DefaultUserAgent,
            )
            is MpvLoadResult.Unavailable -> UnavailablePlayerController()
        }
    }
    single<VideoSurfaceRenderer> { MpvVideoSurfaceRenderer }
}

internal object NoDecoderCapabilities : DecoderCapabilities {
    override fun video(codec: VideoCodec, width: Int, height: Int, fps: Int, hdr: Boolean): DecoderSupport =
        DecoderSupport.Unsupported

    override fun audio(codecName: String): DecoderSupport = DecoderSupport.Unsupported
}

/** Bound when libmpv cannot be loaded: every `load` ends in `Error(UnsupportedFormat)` with a fixed message. */
@Suppress("TooManyFunctions") // the PlayerController surface
internal class UnavailablePlayerController : PlayerController {
    private val _state = MutableStateFlow(PlayerState.Initial)
    override val state: StateFlow<PlayerState> = _state.asStateFlow()
    override val progress: StateFlow<PlaybackProgress> =
        MutableStateFlow(PlaybackProgress(Duration.ZERO, Duration.ZERO, null)).asStateFlow()
    override val events: SharedFlow<PlayerEvent> = MutableSharedFlow()
    override val cues: StateFlow<List<SubtitleCue>> = MutableStateFlow<List<SubtitleCue>>(emptyList()).asStateFlow()
    private var released = false

    override fun load(
        item: PlaybackItem,
        preferences: PlaybackPreferences,
        startPosition: Duration,
        playWhenReady: Boolean,
    ) {
        alive()
        _state.value = PlayerState.Initial.copy(
            status = PlaybackStatus.Error,
            videoId = item.videoId,
            isLive = item.isLive,
            preferences = preferences,
            playWhenReady = playWhenReady,
            error = PlayerError.UnsupportedFormat(MESSAGE),
        )
    }

    override fun play(): Unit = alive()

    override fun pause(): Unit = alive()

    override fun seekTo(position: Duration, reason: SeekReason): Unit = alive()

    override fun seekBy(offset: Duration): Unit = alive()

    override fun stop() {
        alive()
        _state.value = PlayerState.Initial
    }

    override fun release() {
        released = true
        _state.value = PlayerState.Initial
    }

    override fun setSpeed(speed: Float) {
        alive()
        require(speed in MIN_SPEED..MAX_SPEED) { "Speed must be in $MIN_SPEED..$MAX_SPEED" }
        _state.update { it.copy(speed = speed) }
    }

    override fun setVolume(volume: Float) {
        alive()
        require(volume in 0f..1f) { "Volume must be in 0..1" }
        _state.update { it.copy(volume = volume) }
    }

    override fun setVideoQuality(preference: VideoQualityPreference): Unit = alive()

    override fun setCodecPreference(preference: CodecPreference): Unit = alive()

    override fun setAudio(preference: AudioPreference): Unit = alive()

    override fun setSubtitles(preference: SubtitlePreference): Unit = alive()

    private fun alive() = check(!released) { "PlayerController was released" }

    companion object {
        const val MESSAGE: String = "Video player unavailable"
        private const val MIN_SPEED = 0.25f
        private const val MAX_SPEED = 4.0f
    }
}
