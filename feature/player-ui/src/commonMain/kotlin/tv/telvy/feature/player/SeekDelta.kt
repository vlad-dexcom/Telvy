package tv.telvy.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.tabularNumbers
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.player_seek_delta_back
import tv.telvy.core.resources.player_seek_delta_forward
import tv.telvy.core.resources.player_seek_step_minutes
import tv.telvy.core.resources.player_seek_step_seconds
import tv.telvy.core.ui.TelvyFormat
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.player.api.PlaybackProgress
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * The seek gesture as a bar container sees it (progressive-seek §3.8). Provided per container (overlay, `SEEK_FLASH`)
 * so a hidden container keeps its last value and is never invalidated by the gesture's ticks. Read only in the draw
 * or layout phase, or by leaves (`TIME`, `CHAPTER_TITLE`, `SEEK_DELTA`).
 */
internal val LocalSeekScrub = staticCompositionLocalOf<State<SeekScrub?>> { NoScrub }

private val NoScrub: State<SeekScrub?> = mutableStateOf(null)

/** [scrub] while [shown] is true, otherwise the last shown value (like [rememberShownProgress]). */
@Composable
internal fun rememberShownScrub(scrub: State<SeekScrub?>, shown: () -> Boolean): State<SeekScrub?> =
    remember(scrub) {
        var last = scrub.value
        derivedStateOf { if (shown()) scrub.value.also { last = it } else last }
    }

/** [progress] with the position replaced by the gesture's preview target (§3.7: `TIME` and the chapter follow it). */
@Composable
internal fun rememberPreviewProgress(progress: State<PlaybackProgress>): State<PlaybackProgress> {
    val scrub = LocalSeekScrub.current
    return remember(progress, scrub) {
        derivedStateOf {
            val p = progress.value
            scrub.value?.let { p.copy(position = it.target) } ?: p
        }
    }
}

/**
 * A seek bar with the `SEEK_DELTA` pill (§3.7) centred above the preview point, `spacing.s` above the bar and kept
 * inside the bar's horizontal bounds. The pill's position is read in the placement phase only.
 */
@Composable
internal fun ScrubbedBar(progress: State<PlaybackProgress>, modifier: Modifier, bar: @Composable () -> Unit) {
    val scrub = LocalSeekScrub.current
    val gap = TelvyTheme.spacing.s
    Layout(content = {
        bar()
        SeekDelta(scrub)
    }, modifier = modifier) { measurables, constraints ->
        val track = measurables[0].measure(constraints)
        val pill = measurables[1].measure(Constraints())
        layout(track.width, track.height) {
            track.place(0, 0)
            val target = scrub.value?.target
            val duration = progress.value.duration
            val fraction = if (target != null && duration != null && duration > Duration.ZERO) {
                (target / duration).toFloat()
            } else {
                0f
            }
            val x = seekDeltaX(track.width.toFloat(), pill.width.toFloat(), fraction).roundToInt()
            pill.place(x, -pill.height - gap.roundToPx())
        }
    }
}

/** Left edge of a [pillWidthPx] pill centred on [fraction] of a [barWidthPx] bar, clamped inside the bar (§3.7). */
internal fun seekDeltaX(barWidthPx: Float, pillWidthPx: Float, fraction: Float): Float {
    val centre = barWidthPx * fraction.coerceIn(0f, 1f)
    return (centre - pillWidthPx / 2).coerceIn(0f, (barWidthPx - pillWidthPx).coerceAtLeast(0f))
}

/**
 * `SEEK_DELTA` (§3.7): "» +4:30 · 1 min". Kept composed; hidden (no layout, no semantics) while there is no gesture,
 * showing the last one. One merged content description, not focusable, no live region.
 */
@Composable
private fun SeekDelta(scrub: State<SeekScrub?>) {
    LocalPlayerProbe.current?.let { probe -> SideEffect { probe.seekDeltaCompositions++ } }
    val current = scrub.value
    val held = remember { arrayOfNulls<SeekScrub>(1) }
    if (current != null) held[0] = current
    val s = held[0]
    Box(if (current != null) Modifier else HiddenOverlay) {
        if (s != null) SeekDeltaPill(s)
    }
}

@Composable
private fun SeekDeltaPill(s: SeekScrub) {
    val colors = TelvyTheme.colors
    val spacing = TelvyTheme.spacing
    val forward = if (s.delta == Duration.ZERO) s.forward else s.delta > Duration.ZERO
    val amount = TelvyFormat.duration(s.delta.absoluteValue)
    val description = stringResource(
        if (forward) Res.string.player_seek_delta_forward else Res.string.player_seek_delta_back,
        amount,
    )
    val delta = (if (forward) "+" else "\u2212") + amount
    val text = if (s.holding) "$delta \u00B7 ${stepLabel(s.step)}" else delta
    Row(
        modifier = Modifier.testTag(PlayerTags.SEEK_DELTA)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .background(colors.scrim, TelvyTheme.shapes.pill)
            .padding(horizontal = spacing.m, vertical = spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TelvyIcon(
            if (forward) TelvyIcon.FastForward else TelvyIcon.FastRewind,
            contentDescription = null,
            size = 20.dp,
            tint = colors.onScrim,
        )
        TelvyText(
            text,
            style = TelvyTheme.typography.labelLarge.tabularNumbers(),
            color = colors.onScrim,
            maxLines = 1,
        )
    }
}

/** "10 s", "2 min", or m:ss for a step that is not a whole number of minutes (a capped step, e.g. 2:24). */
@Composable
private fun stepLabel(step: Duration): String = when {
    step < 1.minutes -> stringResource(Res.string.player_seek_step_seconds, step.inWholeSeconds.toInt())
    step.inWholeSeconds % SecondsPerMinute == 0L ->
        stringResource(Res.string.player_seek_step_minutes, step.inWholeMinutes.toInt())
    else -> TelvyFormat.duration(step)
}

private const val SecondsPerMinute = 60
