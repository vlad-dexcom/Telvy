package tv.telvy.core.designsystem.focus

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import kotlinx.coroutines.launch
import tv.telvy.core.designsystem.input.InputMode
import tv.telvy.core.designsystem.input.LocalInputMode
import tv.telvy.core.designsystem.theme.LocalTelvyColors
import tv.telvy.core.designsystem.theme.LocalTelvyMotion
import tv.telvy.core.designsystem.theme.LocalTelvyStrokes
import tv.telvy.core.designsystem.theme.TelvyStrokes
import kotlin.math.max
import kotlin.math.min
import androidx.compose.ui.relocation.bringIntoView as bringIntoViewOfParent

/** Maximum distance per side that the focus scale may grow an element (designsystem-v2 §3.7). */
public val FocusMaxScaleGrowth: Dp = 7.dp

/**
 * Maximum distance a focused element may draw outside its bounds: [FocusMaxScaleGrowth] + `focusGap` +
 * `focusRing` of the default [TelvyStrokes] (7 + 2 + 3 = 12dp).
 */
public val FocusBleed: Dp = TelvyStrokes().let { FocusMaxScaleGrowth + it.focusGap + it.focusRing }

/**
 * Focus states v2 (designsystem-v2 §3.7): while the element is focused AND [LocalInputMode] is [InputMode.Remote],
 * draws a double ring outside its outline — `focusRingInner` from 0 to `focusGap`, then `focusRing` from
 * `focusGap` to `focusGap + focusRing` — and scales the content by
 * `min(focusedScale, 1 + 2 × FocusMaxScaleGrowth / max(width, height))`. Draws nothing extra for Touch/Mouse.
 *
 * Ring alpha and scale animate in the draw phase only, with `motion.fastMillis` + `motion.standard`, retargeted
 * from the current value when focus moves, and snap when `motion.reduced` (§3.6 M2–M4). In Remote mode a
 * bring-into-view request from the element (e.g. focus moving into a scrolled list) is grown by [FocusBleed], so
 * scrolling containers keep the whole ring visible.
 *
 * Place it before the focusable/clickable modifier it observes and before any `clip`.
 */
public fun Modifier.focusHighlight(shape: Shape = RectangleShape, focusedScale: Float = 1.04f): Modifier =
    this then FocusHighlightElement(shape, focusedScale)

/**
 * For scrollable containers that host [focusHighlight] items: grows the container's clip/draw area by [FocusBleed]
 * on the given axes while keeping its layout position and size, so the caller adds the same `contentPadding` and
 * items stay exactly where they were. Usage: `LazyRow(modifier = Modifier.focusBleed(horizontal = true),
 * contentPadding = PaddingValues(horizontal = FocusBleed))`.
 */
public fun Modifier.focusBleed(horizontal: Boolean = false, vertical: Boolean = false): Modifier =
    if (!horizontal && !vertical) {
        this
    } else {
        layout { measurable, constraints ->
            val bleed = FocusBleed.roundToPx()
            val dx = if (horizontal) bleed else 0
            val dy = if (vertical) bleed else 0
            val placeable = measurable.measure(constraints.offset(horizontal = 2 * dx, vertical = 2 * dy))
            val width = (placeable.width - 2 * dx).coerceAtLeast(0)
            val height = (placeable.height - 2 * dy).coerceAtLeast(0)
            layout(width, height) { placeable.place(-dx, -dy) }
        }
    }

private data class FocusHighlightElement(
    val shape: Shape,
    val focusedScale: Float,
) : ModifierNodeElement<FocusHighlightNode>() {
    override fun create(): FocusHighlightNode = FocusHighlightNode(shape, focusedScale)

    override fun update(node: FocusHighlightNode) {
        node.shape = shape
        node.focusedScale = focusedScale
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "focusHighlight"
        properties["shape"] = shape
        properties["focusedScale"] = focusedScale
    }
}

private class FocusHighlightNode(
    var shape: Shape,
    var focusedScale: Float,
) : Modifier.Node(),
    FocusEventModifierNode,
    DrawModifierNode,
    CompositionLocalConsumerModifierNode,
    BringIntoViewModifierNode {
    private var focused = false

    /** 0 = unfocused, 1 = focused; read only in draw, so animating it never relayouts or recomposes (M2). */
    private val progress = Animatable(0f)

    override fun onFocusEvent(focusState: FocusState) {
        val changed = focused != focusState.isFocused
        focused = focusState.isFocused
        val target = if (focused) 1f else 0f
        // Also restarts a run cancelled by a detach (e.g. a reused lazy item) that stopped short of its target.
        val settled = progress.targetValue == target && (progress.isRunning || progress.value == target)
        if (!isAttached || !changed && settled) return
        val motion = currentValueOf(LocalTelvyMotion)
        val animate = !motion.reduced && currentValueOf(LocalInputMode) == InputMode.Remote
        // A new run cancels the previous one (Animatable's mutator), so fast D-pad repeat retargets (M3).
        coroutineScope.launch {
            if (animate) {
                progress.animateTo(target, tween(motion.fastMillis, easing = motion.standard))
            } else {
                progress.snapTo(target)
            }
        }
    }

    // Composition locals and progress read during draw are observed: changes invalidate only the draw.
    override fun ContentDrawScope.draw() {
        val fraction = progress.value
        if (fraction == 0f || currentValueOf(LocalInputMode) != InputMode.Remote) {
            drawContent()
            return
        }
        val longest = max(size.width, size.height)
        val cap = if (longest > 0f) 1f + 2f * FocusMaxScaleGrowth.toPx() / longest else 1f
        val scale = 1f + (min(focusedScale, cap) - 1f) * fraction
        scale(scale) { this@draw.drawContent() }

        val colors = currentValueOf(LocalTelvyColors)
        val strokes = currentValueOf(LocalTelvyStrokes)
        val gap = strokes.focusGap.toPx()
        val ring = strokes.focusRing.toPx()
        val outline = shape.createOutline(size, layoutDirection, this)
        val center = Offset(size.width / 2f, size.height / 2f)
        drawOutline(
            outline.scaledAndGrown(scale, center, gap / 2f),
            colors.focusRingInner,
            alpha = fraction,
            style = Stroke(gap),
        )
        drawOutline(
            outline.scaledAndGrown(scale, center, gap + ring / 2f),
            colors.focusRing,
            alpha = fraction,
            style = Stroke(ring),
        )
    }

    /**
     * Grows the request by [FocusBleed] on every side in Remote mode (no growth for Touch/Mouse), so the parent
     * scroller brings the whole ring into view; containers provide that room with `focusBleed` + `contentPadding`.
     */
    override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) {
        val grow = if (currentValueOf(LocalInputMode) == InputMode.Remote) {
            with(requireDensity()) { FocusBleed.toPx() }
        } else {
            0f
        }
        val own = requireLayoutCoordinates()
        bringIntoViewOfParent {
            val rect = boundsProvider()
            if (rect == null || !childCoordinates.isAttached || !own.isAttached) {
                null
            } else {
                rect.translate(own.localPositionOf(childCoordinates, Offset.Zero)).inflate(grow)
            }
        }
    }
}

/** This outline scaled by [scale] about [center], then grown outward by [grow] (corner radii grow too). */
private fun Outline.scaledAndGrown(scale: Float, center: Offset, grow: Float): Outline = when (this) {
    is Outline.Rectangle -> Outline.Rectangle(rect.scaled(scale, center).inflate(grow))
    is Outline.Rounded -> Outline.Rounded(roundRect.scaled(scale, center).grown(grow))
    is Outline.Generic -> {
        val bounds = path.getBounds()
        val target = bounds.scaled(scale, center).inflate(grow)
        val matrix = Matrix().apply {
            translate(target.left, target.top)
            if (bounds.width > 0f && bounds.height > 0f) {
                scale(target.width / bounds.width, target.height / bounds.height)
            }
            translate(-bounds.left, -bounds.top)
        }
        Outline.Generic(
            Path().apply {
                addPath(path)
                transform(matrix)
            },
        )
    }
}

private fun Rect.scaled(scale: Float, center: Offset): Rect = Rect(
    left = center.x + (left - center.x) * scale,
    top = center.y + (top - center.y) * scale,
    right = center.x + (right - center.x) * scale,
    bottom = center.y + (bottom - center.y) * scale,
)

private fun RoundRect.scaled(scale: Float, center: Offset): RoundRect {
    val box = Rect(left, top, right, bottom).scaled(scale, center)
    return RoundRect(
        rect = box,
        topLeft = topLeftCornerRadius.times(scale),
        topRight = topRightCornerRadius.times(scale),
        bottomRight = bottomRightCornerRadius.times(scale),
        bottomLeft = bottomLeftCornerRadius.times(scale),
    )
}

private fun RoundRect.grown(grow: Float): RoundRect = RoundRect(
    rect = Rect(left - grow, top - grow, right + grow, bottom + grow),
    topLeft = topLeftCornerRadius.grown(grow),
    topRight = topRightCornerRadius.grown(grow),
    bottomRight = bottomRightCornerRadius.grown(grow),
    bottomLeft = bottomLeftCornerRadius.grown(grow),
)

private fun CornerRadius.grown(grow: Float): CornerRadius =
    if (x <= 0f || y <= 0f) CornerRadius.Zero else CornerRadius(x + grow, y + grow)
