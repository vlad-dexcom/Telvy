package tv.telvy.core.designsystem.focus

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import kotlinx.coroutines.launch
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.input.InputMode
import tv.telvy.core.designsystem.input.LocalInputMode
import tv.telvy.core.designsystem.theme.LocalTelvyColors
import tv.telvy.core.designsystem.theme.LocalTelvyMotion
import tv.telvy.core.designsystem.theme.LocalTelvyStrokes
import tv.telvy.core.designsystem.theme.TelvyStrokes
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import androidx.compose.ui.relocation.bringIntoView as bringIntoViewOfParent

/** Maximum distance per side that the focus scale may grow an element (designsystem-v2 §3.7). */
public val FocusMaxScaleGrowth: Dp = 7.dp

/**
 * Maximum distance a focused element may draw outside its bounds: [FocusMaxScaleGrowth] + `focusGap` +
 * `focusRing` of the default [TelvyStrokes] (7 + 2 + 3 = 12dp).
 */
public val FocusBleed: Dp = TelvyStrokes().let { FocusMaxScaleGrowth + it.focusGap + it.focusRing }

/**
 * Maximum distance a glowing focused element may draw outside its bounds: [FocusMaxScaleGrowth] + `focusGlow` of
 * the default [TelvyStrokes] (7 + 28 = 35dp; designsystem-v2 §3.7.1).
 */
public val FocusGlowBleed: Dp = FocusMaxScaleGrowth + TelvyStrokes().focusGlow

/** Bleed for containers that host glow items: [FocusGlowBleed] on TV, [FocusBleed] elsewhere (no glow there). */
public val containerFocusBleed: Dp
    @Composable
    @ReadOnlyComposable
    get() = if (LocalAdaptiveInfo.current.deviceType == DeviceType.Tv) FocusGlowBleed else FocusBleed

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
 * With [glow] (designsystem-v2 §3.7.1, cards only) the element also draws, behind its content and only on
 * [DeviceType.Tv] in Remote mode, a glow in the element's rounded-rect shape: `colors.focusGlow` at full alpha up to
 * the ring's outer edge, fading linearly to 0 at `strokes.focusGlow` beyond the scaled outline, with the same
 * animation progress; bring-into-view then grows by [FocusGlowBleed].
 *
 * Place it before the focusable/clickable modifier it observes and before any `clip`.
 */
public fun Modifier.focusHighlight(
    shape: Shape = RectangleShape,
    focusedScale: Float = 1.04f,
    glow: Boolean = false,
): Modifier = this then FocusHighlightElement(shape, focusedScale, glow)

/**
 * For scrollable containers that host [focusHighlight] items: grows the container's clip/draw area by [bleed]
 * on the given axes while keeping its layout position and size, so the caller adds the same `contentPadding` and
 * items stay exactly where they were. Usage: `LazyRow(modifier = Modifier.focusBleed(horizontal = true),
 * contentPadding = PaddingValues(horizontal = FocusBleed))`; containers of glow items pass [containerFocusBleed].
 */
public fun Modifier.focusBleed(
    horizontal: Boolean = false,
    vertical: Boolean = false,
    bleed: Dp = FocusBleed,
): Modifier =
    if (!horizontal && !vertical) {
        this
    } else {
        layout { measurable, constraints ->
            val bleed = bleed.roundToPx()
            val dx = if (horizontal) bleed else 0
            val dy = if (vertical) bleed else 0
            val placeable = measurable.measure(constraints.offset(horizontal = 2 * dx, vertical = 2 * dy))
            val width = (placeable.width - 2 * dx).coerceAtLeast(0)
            val height = (placeable.height - 2 * dy).coerceAtLeast(0)
            layout(width, height) { placeable.place(-dx, -dy) }
        }
    }

/** Number of focus-glow brushes built so far (designsystem-v2 AC-38); read only by tests. */
internal var focusGlowBrushCount: Int = 0
    private set

/** Glow slices (§3.7.1 G1): four edge bands, then the top-left, top-right, bottom-right, bottom-left corners. */
private const val GlowSlices = 8
private const val SliceTop = 0
private const val SliceRight = 1
private const val SliceBottom = 2
private const val SliceLeft = 3
private const val SliceTopLeft = 4
private const val SliceTopRight = 5
private const val SliceBottomRight = 6
private const val SliceBottomLeft = 7

private data class FocusHighlightElement(
    val shape: Shape,
    val focusedScale: Float,
    val glow: Boolean,
) : ModifierNodeElement<FocusHighlightNode>() {
    override fun create(): FocusHighlightNode = FocusHighlightNode(shape, focusedScale, glow)

    override fun update(node: FocusHighlightNode) {
        node.shape = shape
        node.focusedScale = focusedScale
        node.glow = glow
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "focusHighlight"
        properties["shape"] = shape
        properties["focusedScale"] = focusedScale
        properties["glow"] = glow
    }
}

private class FocusHighlightNode(
    var shape: Shape,
    var focusedScale: Float,
    var glow: Boolean,
) : Modifier.Node(),
    FocusEventModifierNode,
    DrawModifierNode,
    CompositionLocalConsumerModifierNode,
    BringIntoViewModifierNode {
    private var focused = false

    /** 0 = unfocused, 1 = focused; read only in draw, so animating it never relayouts or recomposes (M2). */
    private val progress = Animatable(0f)

    // Glow cache (§3.7.1): rebuilt only when one of these inputs changes, never per frame or animation step.
    private val glowRects = arrayOfNulls<Rect>(GlowSlices)
    private val glowBrushes = arrayOfNulls<Brush>(GlowSlices)
    private var glowShape: Shape? = null
    private var glowDensity = Float.NaN
    private var glowDirection: LayoutDirection? = null
    private var glowSize = Size.Unspecified
    private var glowExtent = Float.NaN
    private var glowStart = Float.NaN
    private var glowScale = Float.NaN
    private var glowColor = Color.Unspecified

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
        val settledScale = min(focusedScale, cap)
        val scale = 1f + (settledScale - 1f) * fraction
        val colors = currentValueOf(LocalTelvyColors)
        val strokes = currentValueOf(LocalTelvyStrokes)
        val outline = shape.createOutline(size, layoutDirection, this)
        if (glow && currentValueOf(LocalAdaptiveInfo).deviceType == DeviceType.Tv) {
            val start = (strokes.focusGap + strokes.focusRing).toPx()
            drawGlow(outline, colors.focusGlow, start, strokes.focusGlow.toPx(), settledScale, scale, fraction)
        }
        scale(scale) { this@draw.drawContent() }

        val gap = strokes.focusGap.toPx()
        val ring = strokes.focusRing.toPx()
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
     * The §3.7.1 glow in the element's shape: its iso-alpha lines are rounded rectangles concentric with the scaled
     * outline. Alpha is `peak` up to [start] (the ring's outer edge) and falls linearly to 0 at [extent] beyond the
     * outline. Drawn as eight cached slices: four edge bands with linear gradients across the edge and four corner
     * squares with radial gradients centred on the corner-rounding centres. Animation only scales the slices about
     * the centre (from the settled to the current scale) and sets their alpha to [fraction]; nothing is allocated.
     */
    @Suppress("LongParameterList")
    private fun ContentDrawScope.drawGlow(
        outline: Outline,
        color: Color,
        start: Float,
        extent: Float,
        settledScale: Float,
        scale: Float,
        fraction: Float,
    ) {
        if (extent <= start || color.alpha == 0f) return
        buildGlow(outline, color, start, extent, settledScale)
        val k = scale / settledScale
        scale(k, pivot = Offset(size.width / 2f, size.height / 2f)) {
            for (i in 0 until GlowSlices) {
                val rect = glowRects[i]
                val brush = glowBrushes[i]
                if (rect != null && brush != null) drawRect(brush, rect.topLeft, rect.size, alpha = fraction)
            }
        }
    }

    @Suppress("SpreadOperator", "LongMethod") // Built only on a cache miss, never per frame.
    private fun ContentDrawScope.buildGlow(
        outline: Outline,
        color: Color,
        start: Float,
        extent: Float,
        settledScale: Float,
    ) {
        val sameLayout = glowShape == shape && glowSize == size && glowDensity == density &&
            glowDirection == layoutDirection
        val sameTokens = glowExtent == extent && glowStart == start && glowScale == settledScale && glowColor == color
        if (sameLayout && sameTokens) return
        focusGlowBrushCount++
        glowShape = shape
        glowDensity = density
        glowDirection = layoutDirection
        glowSize = size
        glowExtent = extent
        glowStart = start
        glowScale = settledScale
        glowColor = color
        val c = Offset(size.width / 2f, size.height / 2f)
        val r = Rect(0f, 0f, size.width, size.height).scaled(settledScale, c)
        val radii = (outline as? Outline.Rounded)?.roundRect
        // Corner radii (scaled, capped at half the shorter side): top-left, top-right, bottom-right, bottom-left.
        val cap = min(r.width, r.height) / 2f
        fun radius(corner: CornerRadius?) = ((corner?.x ?: 0f) * settledScale).coerceIn(0f, cap)
        val tl = radius(radii?.topLeftCornerRadius)
        val tr = radius(radii?.topRightCornerRadius)
        val br = radius(radii?.bottomRightCornerRadius)
        val bl = radius(radii?.bottomLeftCornerRadius)
        val clear = color.copy(alpha = 0f)
        val peak = start / extent
        // Edge bands: fraction 0 at the outline, 1 at `extent` beyond it (reversed for top/left).
        val outward = arrayOf(0f to color, peak to color, 1f to clear)
        val inward = arrayOf(0f to clear, 1f - peak to color, 1f to color)
        // Bands and corners meet on pixel-snapped lines; alpha is continuous across them, so no seams.
        val top = round(r.top)
        val bottom = round(r.bottom)
        val left = round(r.left)
        val right = round(r.right)
        val outerTop = round(r.top - extent)
        val outerBottom = round(r.bottom + extent)
        val outerLeft = round(r.left - extent)
        val outerRight = round(r.right + extent)
        glowRects[SliceTop] = Rect(round(r.left + tl), outerTop, round(r.right - tr), top)
        glowBrushes[SliceTop] = Brush.verticalGradient(*inward, startY = r.top - extent, endY = r.top)
        glowRects[SliceRight] = Rect(round(r.right), round(r.top + tr), outerRight, round(r.bottom - br))
        glowBrushes[SliceRight] = Brush.horizontalGradient(*outward, startX = r.right, endX = r.right + extent)
        glowRects[SliceBottom] = Rect(round(r.left + bl), bottom, round(r.right - br), outerBottom)
        glowBrushes[SliceBottom] = Brush.verticalGradient(*outward, startY = r.bottom, endY = r.bottom + extent)
        glowRects[SliceLeft] = Rect(outerLeft, round(r.top + tl), left, round(r.bottom - bl))
        glowBrushes[SliceLeft] = Brush.horizontalGradient(*inward, startX = r.left - extent, endX = r.left)
        // Corners: distance from the rounding centre = radius + distance beyond the outline.
        fun corner(index: Int, rc: Float, centre: Offset, rect: Rect) {
            val outer = rc + extent
            glowRects[index] = rect
            glowBrushes[index] = Brush.radialGradient(
                0f to color,
                (rc + start) / outer to color,
                1f to clear,
                center = centre,
                radius = outer,
            )
        }
        val tlx = round(r.left + tl)
        val tly = round(r.top + tl)
        val trx = round(r.right - tr)
        val trY = round(r.top + tr)
        val brx = round(r.right - br)
        val bry = round(r.bottom - br)
        val blx = round(r.left + bl)
        val bly = round(r.bottom - bl)
        corner(SliceTopLeft, tl, Offset(r.left + tl, r.top + tl), Rect(outerLeft, outerTop, tlx, tly))
        corner(SliceTopRight, tr, Offset(r.right - tr, r.top + tr), Rect(trx, outerTop, outerRight, trY))
        corner(SliceBottomRight, br, Offset(r.right - br, r.bottom - br), Rect(brx, bry, outerRight, outerBottom))
        corner(SliceBottomLeft, bl, Offset(r.left + bl, r.bottom - bl), Rect(outerLeft, bly, blx, outerBottom))
    }

    /**
     * Grows the request by [FocusBleed] ([FocusGlowBleed] for glow elements on TV) on every side in Remote mode (no
     * growth for Touch/Mouse), so the parent scroller brings the whole ring and glow into view; containers provide
     * that room with `focusBleed` + `contentPadding`.
     */
    override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) {
        val grow = if (currentValueOf(LocalInputMode) == InputMode.Remote) {
            val glowing = glow && currentValueOf(LocalAdaptiveInfo).deviceType == DeviceType.Tv
            with(requireDensity()) { (if (glowing) FocusGlowBleed else FocusBleed).toPx() }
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
