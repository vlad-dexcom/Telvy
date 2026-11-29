package tv.telvy.player.mpv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.ui.ScaleMode
import tv.telvy.player.api.ui.VideoSurfaceRenderer

/** VideoSurfaceRenderer for any [MpvPlayerController]; ignores (no-op box) controllers of another engine. */
public object MpvVideoSurfaceRenderer : VideoSurfaceRenderer {
    @Composable
    override fun VideoSurface(controller: PlayerController, modifier: Modifier, scaleMode: ScaleMode) {
        if (controller is MpvPlayerController) {
            MpvVideoSurface(controller.renderHost, modifier, scaleMode)
        } else {
            Box(modifier.background(Color.Black))
        }
    }
}
