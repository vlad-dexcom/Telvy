package tv.telvy.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.koin.core.Koin
import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.feature.player.FullscreenControl
import tv.telvy.feature.player.PlaybackDefaults
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.feature.player.UnavailablePlayerEngine
import tv.telvy.player.api.FrameRateController
import tv.telvy.player.api.NoOpFrameRateController
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.ui.VideoSurfaceRenderer
import tv.telvy.player.mpv.MpvLoadResult
import tv.telvy.player.mpv.MpvVideoSurfaceRenderer
import tv.telvy.player.mpv.mpvPlayerModule

/**
 * Desktop engine (features-public §3.10, AC-42): libmpv through [mpvPlayerModule] when its verified natives load,
 * otherwise [UnavailablePlayerEngine] (AC-38: the player shows "player unavailable", the app keeps running).
 */
internal actual fun playerEngineModule(): Module = module {
    includes(mpvPlayerModule)
    single { DesktopFullscreenControl() }
    single<PlayerEngine> {
        when (get<MpvLoadResult>()) {
            is MpvLoadResult.Loaded -> MpvPlayerEngine(getKoin(), get<DesktopFullscreenControl>())
            is MpvLoadResult.Unavailable -> UnavailablePlayerEngine
        }
    }
}

/**
 * Desktop app override of the [PlayerEngineLoader] (features-public §3.10): the engine, and with it
 * `MpvRuntime.load()` (hashing the natives, loading libmpv, the decoder probe), is created on the IO dispatcher. The
 * app starts it at startup, so the first player open neither freezes the window nor usually waits.
 */
public val desktopPlayerEngineLoaderModule: Module = module {
    single {
        val koin = getKoin()
        PlayerEngineLoader(get<DispatcherProvider>().io) { koin.get<PlayerEngine>() }
    }
}

/** Window fullscreen for the player (§7 decision 12); the Desktop window applies [isFullscreen] to its placement. */
public class DesktopFullscreenControl : FullscreenControl {
    private val state = MutableStateFlow(false)
    override val isFullscreen: StateFlow<Boolean> = state.asStateFlow()

    override fun setFullscreen(value: Boolean) {
        state.value = value
    }
}

private class MpvPlayerEngine(private val koin: Koin, override val fullscreen: FullscreenControl) : PlayerEngine {
    /** A new libmpv controller per player screen (mpvPlayerModule binds PlayerController as a factory). */
    override fun createController(): PlayerController = koin.get()

    override val surfaceRenderer: VideoSurfaceRenderer = MpvVideoSurfaceRenderer
    override val frameRateController: FrameRateController = NoOpFrameRateController
    override val defaults: PlaybackDefaults = PlaybackDefaults(allowSoftwareDecoding = true, preferHdr = false)
}
