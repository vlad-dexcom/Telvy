package tv.telvy.app

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import okhttp3.Call
import tv.telvy.core.network.createMediaOkHttpClient
import tv.telvy.feature.player.PictureInPictureControl
import tv.telvy.feature.player.PlaybackDefaults
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.player.api.DecoderCapabilities
import tv.telvy.player.api.FrameRateController
import tv.telvy.player.api.NoOpFrameRateController
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.ui.ScaleMode
import tv.telvy.player.api.ui.VideoSurfaceRenderer
import tv.telvy.player.media3.Media3Config
import tv.telvy.player.media3.Media3PlayerController
import tv.telvy.player.media3.Media3VideoSurfaceRenderer
import tv.telvy.player.media3.MediaCodecDecoderCapabilities

/**
 * Android [PlayerEngine] on `:player:media3` (player-media3 §6.3): the hardened media OkHttp client,
 * MediaCodec decoder capabilities, `allowSoftwareDecoding = !isTv`, AFR and PiP on TV only. Each controller is
 * registered with the [holder] so MediaSession and PiP follow it.
 */
internal class Media3PlayerEngine(
    private val context: Context,
    private val holder: PlayerActivityHolder,
    private val isTv: Boolean,
    private val verboseLogging: Boolean,
) : PlayerEngine {
    private val callFactory: Call.Factory by lazy { createMediaOkHttpClient() }
    private val decoders: DecoderCapabilities by lazy { MediaCodecDecoderCapabilities(context) }
    private val config = Media3Config(isTv = isTv, verboseLogging = verboseLogging)

    override fun createController(): PlayerController {
        val controller = Media3PlayerController(context, callFactory, decoders, config)
        return TrackedController(controller) { holder.onControllerReleased(controller) }
            .also { holder.onControllerCreated(controller, pipEnabled = isTv) }
    }

    override val surfaceRenderer: VideoSurfaceRenderer = TrackedSurfaceRenderer

    override val frameRateController: FrameRateController
        get() = if (isTv) holder.frameRateController(config) ?: NoOpFrameRateController else NoOpFrameRateController

    override val defaults: PlaybackDefaults = PlaybackDefaults(allowSoftwareDecoding = !isTv, preferHdr = false)

    override val pictureInPicture: PictureInPictureControl? = if (isTv) holder.pictureInPicture else null
}

/** Forwards to the Media3 controller and tells the holder when it is released. */
private class TrackedController(
    val delegate: Media3PlayerController,
    private val onRelease: () -> Unit,
) : PlayerController by delegate {
    override fun release() {
        delegate.release()
        onRelease()
    }
}

/** [Media3VideoSurfaceRenderer] needs the Media3 controller itself, not the tracking wrapper. */
private object TrackedSurfaceRenderer : VideoSurfaceRenderer {
    @Composable
    override fun VideoSurface(controller: PlayerController, modifier: Modifier, scaleMode: ScaleMode) {
        val media3 = (controller as? TrackedController)?.delegate ?: controller
        Media3VideoSurfaceRenderer.VideoSurface(media3, modifier, scaleMode)
    }
}
