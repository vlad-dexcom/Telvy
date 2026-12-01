package tv.telvy.core.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.theme.TelvyTheme

private val SwitchWidth = 40.dp
private val SwitchHeight = 24.dp
private val SwitchWidthTv = 50.dp
private val SwitchHeightTv = 30.dp
private val RadioSize = 20.dp
private val RadioSizeTv = 25.dp
private val RadioStroke = 2.dp
private const val ThumbInsetFraction = 1f / 6f
private const val RadioDotFraction = 0.25f

/**
 * Visual switch (track 40×24 dp, TV 50×30 dp, pill), not a focus target: the row is (screens-restyle §3.2). On:
 * track `primary`, thumb `onPrimary` at the end. Off: track `surfaceVariant` + `outlineStrong` hairline, thumb
 * `onSurfaceVariant` at the start. The thumb position, not only colour, shows the state; its movement is a draw-phase
 * animation (`motion.fastMillis`), snapped when `motion.reduced`.
 */
@Composable
public fun TelvySwitch(checked: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val tv = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
    val colors = TelvyTheme.colors
    val motion = TelvyTheme.motion
    val hairline = TelvyTheme.strokes.hairline
    val target = if (checked) 1f else 0f
    val position = remember { Animatable(target) }
    LaunchedEffect(target, motion.reduced) {
        if (motion.reduced) {
            position.snapTo(target)
        } else {
            position.animateTo(target, tween(motion.fastMillis, easing = motion.standard))
        }
    }
    Canvas(
        modifier
            .size(if (tv) SwitchWidthTv else SwitchWidth, if (tv) SwitchHeightTv else SwitchHeight)
            .alpha(if (enabled) 1f else TelvyTheme.states.disabledAlpha),
    ) {
        val radius = CornerRadius(size.height / 2f)
        drawRoundRect(if (checked) colors.primary else colors.surfaceVariant, cornerRadius = radius)
        if (!checked) {
            val stroke = hairline.toPx()
            drawRoundRect(
                colors.outlineStrong,
                topLeft = Offset(stroke / 2f, stroke / 2f),
                size = Size(size.width - stroke, size.height - stroke),
                cornerRadius = radius,
                style = Stroke(stroke),
            )
        }
        val inset = size.height * ThumbInsetFraction
        val thumb = size.height / 2f - inset
        val start = inset + thumb
        val end = size.width - inset - thumb
        val fraction = if (motion.reduced) target else position.value
        val along = start + (end - start) * fraction
        val x = if (layoutDirection == LayoutDirection.Rtl) size.width - along else along
        drawCircle(if (checked) colors.onPrimary else colors.onSurfaceVariant, thumb, Offset(x, size.height / 2f))
    }
}

/**
 * Visual radio (20 dp, TV 25 dp), not a focus target. Selected: `primary` ring + `primary` dot; unselected:
 * `onSurfaceVariant` ring, no dot.
 */
@Composable
public fun TelvyRadio(selected: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val tv = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
    val colors = TelvyTheme.colors
    Canvas(
        modifier
            .size(if (tv) RadioSizeTv else RadioSize)
            .alpha(if (enabled) 1f else TelvyTheme.states.disabledAlpha),
    ) {
        val stroke = RadioStroke.toPx()
        val color = if (selected) colors.primary else colors.onSurfaceVariant
        drawCircle(color, radius = size.minDimension / 2f - stroke / 2f, style = Stroke(stroke))
        if (selected) drawCircle(color, radius = size.minDimension * RadioDotFraction)
    }
}
