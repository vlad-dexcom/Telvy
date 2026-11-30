package tv.telvy.feature.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import tv.telvy.core.designsystem.theme.TelvyTheme
import kotlin.time.Duration

/** Seek bar track: buffered range, played range and segment markers (§3.7.5). [onSeek] gets a 0..1 fraction. */
@Composable
internal fun TimelineBar(state: PlayerUiState, modifier: Modifier, onSeek: ((Float) -> Unit)?) {
    val duration = state.progress.duration?.takeIf { it > Duration.ZERO && !state.player.isLive }
    val played = duration?.let { fraction(state.progress.position, it) } ?: 0f
    val buffered = duration?.let { fraction(state.progress.bufferedPosition, it) } ?: 0f
    val markers = duration?.let { d -> state.segments.map { fraction(it.start, d) to fraction(it.end, d) } }.orEmpty()
    val playedColor = TelvyTheme.colors.primary
    val segmentColor = TelvyTheme.colors.segmentMarker
    val seek by rememberUpdatedState(onSeek)
    Box(
        modifier
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(played, 0f..1f) }
            .pointerInput(Unit) {
                detectTapGestures { offset -> seek?.invoke((offset.x / size.width).coerceIn(0f, 1f)) }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val h = size.height / TrackThicknessDivisor
            val top = (size.height - h) / 2
            drawRect(TrackColor, Offset(0f, top), Size(size.width, h))
            drawRect(BufferedColor, Offset(0f, top), Size(size.width * buffered, h))
            markers.forEach { (start, end) ->
                drawRect(segmentColor, Offset(size.width * start, top), Size(size.width * (end - start), h))
            }
            drawRect(playedColor, Offset(0f, top), Size(size.width * played, h))
        }
    }
}

private fun fraction(value: Duration, total: Duration): Float = (value / total).toFloat().coerceIn(0f, 1f)

private const val TrackThicknessDivisor = 4f
private val TrackColor = Color.White.copy(alpha = 0.3f)
private val BufferedColor = Color.White.copy(alpha = 0.5f)
