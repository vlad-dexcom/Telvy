package tv.telvy.feature.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.player.api.PlaybackProgress
import kotlin.math.roundToInt
import kotlin.time.Duration

/**
 * Seek bar track (player-overlay-restyle §3.4): track, buffered, SponsorBlock segments, played, chapter gaps and, when
 * [thumb], the thumb. The track is [TrackThin] thick, [TrackThick] while [active] (focused) or pressed; the change
 * animates in the draw phase only ([TelvyTheme.motion]) and snaps under reduced motion. [onSeek] gets a 0..1 fraction.
 * [progress] is read in the draw phase (and, rounded to whole percent, for the semantics), so a progress tick redraws
 * the bar without recomposing it (tv-performance AC-20). During a seek gesture ([LocalSeekScrub]) the played range and
 * the thumb are at the preview target, with a faint marker at the real position while holding (progressive-seek §3.7).
 */
@Suppress("LongParameterList", "LongMethod")
@Composable
internal fun TimelineBar(
    state: PlayerUiState,
    progress: State<PlaybackProgress>,
    modifier: Modifier,
    onSeek: ((Float) -> Unit)?,
    active: Boolean = false,
    thumb: Boolean = false,
) {
    val isLive = state.player.isLive
    val live by rememberUpdatedState(isLive)
    val scrub = LocalSeekScrub.current
    val percent by remember(progress, scrub) {
        derivedStateOf { (playedFraction(progress.value, scrub.value, live) * Percent).roundToInt() }
    }
    val colors = TelvyTheme.colors
    val motion = TelvyTheme.motion
    val seek by rememberUpdatedState(onSeek)
    var pressed by remember { mutableStateOf(false) }
    val grown = active || pressed
    val growth = remember { Animatable(if (grown) 1f else 0f) }
    LaunchedEffect(grown, motion.reduced) {
        val target = if (grown) 1f else 0f
        if (motion.reduced) {
            growth.snapTo(target)
        } else {
            growth.animateTo(target, tween(motion.fastMillis, easing = motion.standard))
        }
    }
    val layers = TimelineColors(
        track = colors.outlineStrong,
        buffered = colors.onScrim.copy(alpha = BufferedAlpha),
        segment = colors.segmentMarker,
        played = colors.primary,
        thumb = colors.onScrim,
        thumbDot = colors.primary,
    )
    Box(
        modifier
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(percent / Percent, 0f..1f) }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        tryAwaitRelease()
                        pressed = false
                    },
                    onTap = { offset -> seek?.invoke((offset.x / size.width).coerceIn(0f, 1f)) },
                )
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            // Reduced motion: the target thickness on the very first frame (M4); otherwise the animated value.
            val t = if (motion.reduced) (if (grown) 1f else 0f) else growth.value
            val p = progress.value
            val geometry = timelineGeometry(
                size.width,
                scrub.value?.target ?: p.position,
                p.bufferedPosition,
                p.duration,
                state.segments,
                state.chapters,
                isLive,
            )
            drawTimeline(geometry, layers, t, thumb && geometry.showThumb)
            if (scrub.value?.holding == true && !isLive) {
                drawPositionMarker(p, colors.onScrim.copy(alpha = MarkerAlpha), t)
            }
        }
    }
}

private fun playedFraction(progress: PlaybackProgress, scrub: SeekScrub?, isLive: Boolean): Float =
    progress.duration?.takeIf { it > Duration.ZERO && !isLive }
        ?.let { fraction(scrub?.target ?: progress.position, it) } ?: 0f

/** The faint marker at the real playback position while a hold scrubs elsewhere (progressive-seek §3.7). */
private fun DrawScope.drawPositionMarker(progress: PlaybackProgress, color: Color, growth: Float) {
    val duration = progress.duration?.takeIf { it > Duration.ZERO } ?: return
    val fraction = fraction(progress.position, duration)
    val thickness = lerp(TrackThin.toPx(), TrackThick.toPx(), growth)
    val width = MarkerWidth.toPx()
    val height = thickness + MarkerOverhang.toPx() * 2
    val x = (size.width * fraction - width / 2).coerceIn(0f, (size.width - width).coerceAtLeast(0f))
    drawRect(color, Offset(x, (size.height - height) / 2), Size(width, height))
}

private class TimelineColors(
    val track: Color,
    val buffered: Color,
    val segment: Color,
    val played: Color,
    val thumb: Color,
    val thumbDot: Color,
)

private fun DrawScope.drawTimeline(geometry: TimelineGeometry, colors: TimelineColors, growth: Float, thumb: Boolean) {
    val thickness = lerp(TrackThin.toPx(), TrackThick.toPx(), growth)
    val top = (size.height - thickness) / 2
    val width = size.width
    val gap = ChapterGap.toPx()
    // Track pieces between chapter gaps: every layer is drawn per piece, so the video shows through the gaps.
    val pieces = buildList {
        var start = 0f
        geometry.chapterMarkers.forEach { x ->
            add(start to (x - gap / 2))
            start = x + gap / 2
        }
        add(start to width)
    }.filter { it.second > it.first }
    val pill = Path().apply {
        addRoundRect(RoundRect(0f, top, width, top + thickness, CornerRadius(thickness / 2)))
    }
    clipPath(pill) {
        fun range(from: Float, to: Float, color: Color) = pieces.forEach { (a, b) ->
            val left = maxOf(a, from)
            val right = minOf(b, to)
            if (right > left) drawRect(color, Offset(left, top), Size(right - left, thickness))
        }
        range(0f, width, colors.track)
        range(0f, width * geometry.buffered, colors.buffered)
        geometry.segments.forEach { range(width * it.start, width * it.endInclusive, colors.segment) }
        range(0f, width * geometry.played, colors.played)
    }
    if (thumb) {
        val center = Offset(width * geometry.played, size.height / 2)
        drawCircle(colors.thumb, lerp(ThumbSmall.toPx(), ThumbLarge.toPx(), growth) / 2, center)
        drawCircle(colors.thumbDot, ThumbDot.toPx() / 2, center)
    }
}

private fun lerp(from: Float, to: Float, fraction: Float): Float = from + (to - from) * fraction

internal val TrackThin = 4.dp
internal val TrackThick = 8.dp
private val ChapterGap = 2.dp
private val ThumbSmall = 12.dp
private val ThumbLarge = 16.dp
private val ThumbDot = 6.dp
private const val BufferedAlpha = 0.4f
private const val MarkerAlpha = 0.6f
private val MarkerWidth = 2.dp
private val MarkerOverhang = 2.dp
private const val Percent = 100f
