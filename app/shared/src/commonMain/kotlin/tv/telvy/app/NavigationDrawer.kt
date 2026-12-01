package tv.telvy.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.flow.collectLatest
import tv.telvy.core.designsystem.theme.TelvyTheme

/** Layout width of the TV drawer's navigation node, and of its panel while collapsed (navigation-restyle §3.4). */
internal val DrawerCollapsedWidth = 72.dp

/** Panel width while the drawer holds focus. */
private val DrawerExpandedWidth = 240.dp

/**
 * TV drawer state (§3.4): [expanded] follows the navigation group's focus and switches the panel's layout width;
 * [progress] (0 = collapsed, 1 = expanded) is read only in the draw phase.
 */
@Stable
internal class DrawerState {
    var expanded by mutableStateOf(false)
    var reduced by mutableStateOf(false)
    val progress = Animatable(0f)

    /** Drawn reveal fraction; snaps with reduced motion (M4). */
    fun fraction(): Float = if (reduced) (if (expanded) 1f else 0f) else progress.value

    /** Labels fade in with the reveal and disappear at once on collapse. */
    fun labelAlpha(): Float = if (expanded) fraction() else 0f
}

@Composable
internal fun DrawerAnimation(state: DrawerState) {
    val motion = TelvyTheme.motion
    SideEffect { state.reduced = motion.reduced }
    val currentMotion by rememberUpdatedState(motion)
    LaunchedEffect(state) {
        // collectLatest cancels a running reveal: the next one starts from the current value (M3 retargeting).
        snapshotFlow { state.expanded }.collectLatest { expanded ->
            val target = if (expanded) 1f else 0f
            val m = currentMotion
            if (m.reduced) {
                state.progress.snapTo(target)
            } else {
                val easing = if (expanded) m.decelerate else m.accelerate
                state.progress.animateTo(target, tween(m.mediumMillis, easing = easing))
            }
        }
    }
}

/**
 * The drawer panel: laid out 72dp collapsed / 240dp expanded from the start of the 72dp navigation node, overflowing
 * it over the content (one relayout per focus change, never of the content). Background, end edge and the clip of
 * the items follow the reveal in the draw phase only (designsystem-v2 M2).
 */
@Composable
internal fun DrawerPanel(state: DrawerState, items: @Composable () -> Unit) {
    val colors = TelvyTheme.colors
    val hairline = TelvyTheme.strokes.hairline
    val spacing = TelvyTheme.spacing
    Column(
        modifier = Modifier
            .wrapContentWidth(Alignment.Start, unbounded = true)
            .layout { measurable, constraints ->
                val width = (if (state.expanded) DrawerExpandedWidth else DrawerCollapsedWidth).roundToPx()
                val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
                layout(width, placeable.height) { placeable.place(0, 0) }
            }
            .testTag(NavigationDrawerPanelTestTag)
            .fillMaxHeight()
            .drawWithContent {
                val width = lerp(DrawerCollapsedWidth.toPx(), DrawerExpandedWidth.toPx(), state.fraction())
                drawRect(colors.surfaceLow, size = Size(width, size.height))
                val edge = hairline.toPx()
                drawRect(colors.outline, topLeft = Offset(width - edge, 0f), size = Size(edge, size.height))
                // Horizontal reveal only: never clip the focus ring above/below the first and last items.
                clipRect(left = 0f, top = -size.height, right = width, bottom = 2 * size.height) {
                    this@drawWithContent.drawContent()
                }
            }
            .padding(spacing.s),
        verticalArrangement = Arrangement.spacedBy(spacing.s),
    ) {
        items()
    }
}
