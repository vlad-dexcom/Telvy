package tv.telvy.feature.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.tabularNumbers
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.player_time
import tv.telvy.core.ui.TelvyFormat
import tv.telvy.player.api.PlaybackProgress

/**
 * Progress as the overlay shows it (tv-performance F3): [progress] while [shown] is true, otherwise the last shown
 * value, so a hidden overlay is never invalidated by the 250 ms ticks. Neither the caller nor this function reads the
 * value in composition; only the leaves that display it do.
 */
@Composable
internal fun rememberShownProgress(
    progress: StateFlow<PlaybackProgress>,
    shown: () -> Boolean,
): State<PlaybackProgress> {
    val live = progress.collectAsState()
    return remember(progress) {
        var last = progress.value
        derivedStateOf { if (shown()) live.value.also { last = it } else last }
    }
}

/**
 * The time label (`TIME`, player-overlay-restyle §3.3): position, or "position / duration" for a non-live item with a
 * known duration. It recomposes only when the formatted text changes, i.e. at most once per second.
 */
@Composable
internal fun TimeText(progress: State<PlaybackProgress>, isLive: Boolean, modifier: Modifier = Modifier) {
    val text by remember(progress) {
        derivedStateOf {
            val p = progress.value
            TelvyFormat.duration(p.position) to p.duration?.let(TelvyFormat::duration)
        }
    }
    LocalPlayerProbe.current?.let { probe -> SideEffect { probe.timeCompositions++ } }
    val (position, duration) = text
    TelvyText(
        if (isLive || duration == null) position else stringResource(Res.string.player_time, position, duration),
        style = TelvyTheme.typography.labelLarge.tabularNumbers(),
        color = TelvyTheme.colors.onScrim,
        maxLines = 1,
        modifier = modifier,
    )
}

/**
 * Test hook for tv-performance AC-20/AC-21: counts how often the overlay is created and how often its controls and
 * time label compose. Provided only by tests; null (no work) in the app.
 */
internal class PlayerCompositionProbe {
    var overlayCreations = 0
    var overlayCompositions = 0
    var controlsCompositions = 0
    var timeCompositions = 0
    var seekDeltaCompositions = 0
    var seekThumbnailCompositions = 0
    var seekThumbnailRequests = 0
}

internal val LocalPlayerProbe = staticCompositionLocalOf<PlayerCompositionProbe?> { null }
