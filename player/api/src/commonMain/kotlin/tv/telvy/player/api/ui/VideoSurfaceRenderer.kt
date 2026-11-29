package tv.telvy.player.api.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import tv.telvy.player.api.PlayerController

public enum class ScaleMode { Fit, Fill, Zoom }

/** Provided by each engine module through DI; player-ui only knows this interface. */
public interface VideoSurfaceRenderer {
    @Composable
    public fun VideoSurface(controller: PlayerController, modifier: Modifier, scaleMode: ScaleMode)
}
