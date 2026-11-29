package tv.telvy.player.media3

import android.view.SurfaceView
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.ui.ScaleMode
import tv.telvy.player.api.ui.VideoSurfaceRenderer
import kotlin.math.roundToInt

/** SurfaceView-based (HDR-capable, secure-output-capable) surface; no PlayerView, no SubtitleView. */
public object Media3VideoSurfaceRenderer : VideoSurfaceRenderer {
    @Composable
    override fun VideoSurface(controller: PlayerController, modifier: Modifier, scaleMode: ScaleMode) {
        require(controller is Media3PlayerController) { "Media3VideoSurfaceRenderer needs a Media3PlayerController" }
        val video by controller.videoSize.collectAsState()
        BoxWithConstraints(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
            val size = videoLayoutSize(video, IntSize(constraints.maxWidth, constraints.maxHeight), scaleMode)
            val density = LocalDensity.current
            // A new controller gets a new SurfaceView, attached to it and released from it.
            key(controller) {
                AndroidView(
                    factory = { context -> SurfaceView(context).also(controller::setVideoSurfaceView) },
                    modifier = Modifier.requiredSize(
                        with(density) { size.width.toDp() },
                        with(density) { size.height.toDp() },
                    ),
                    onRelease = controller::clearVideoSurfaceView,
                )
            }
        }
    }
}

/**
 * Size of the video view inside [container] (spec §3.2): `Fit` letterboxes, `Fill` stretches to the container, `Zoom`
 * scales to cover (the caller clips). A video without a known size fills the container.
 */
internal fun videoLayoutSize(video: IntSize, container: IntSize, scaleMode: ScaleMode): IntSize {
    val known = video.isPositive() && container.isPositive()
    if (!known || scaleMode == ScaleMode.Fill) return container
    val scaleX = container.width.toFloat() / video.width
    val scaleY = container.height.toFloat() / video.height
    val scale = if (scaleMode == ScaleMode.Fit) minOf(scaleX, scaleY) else maxOf(scaleX, scaleY)
    return IntSize((video.width * scale).roundToInt(), (video.height * scale).roundToInt())
}

private fun IntSize.isPositive(): Boolean = width > 0 && height > 0
