package tv.telvy.core.designsystem.focus

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.zIndex
import tv.telvy.core.designsystem.theme.TelvyTheme
import androidx.compose.ui.relocation.bringIntoView as bringIntoViewOfParent

// Edge-to-edge scrolling (designsystem-v2 §3.5a): scrollers fill the content area up to the screen edge, the safe
// area is only their contentPadding, and on TV a pivot keeps the focused item at the safe-area line.

/**
 * `contentPadding` for a scroller that uses [focusBleed] with the same [padding] and [bleed]: per side
 * `max(padding, bleed)`. Items sit at [padding] from the scroller's bounds, and a focused item has at least [bleed]
 * of unclipped room on every side. With zero [padding] this is the classic `PaddingValues(bleed)` + `focusBleed`.
 */
public fun PaddingValues.withFocusBleed(bleed: Dp): PaddingValues = BleedPadding(this, bleed, extraOnly = false)

/**
 * The per-side variant of [focusBleed]: grows the clip/draw area by `max(0, bleed − padding)` on each side, so with
 * `contentPadding = padding.withFocusBleed(bleed)` items keep their inset [padding] and get [bleed] of room. A side
 * whose [padding] already covers [bleed] (TV safe area 48dp ≥ 35dp glow) is not grown at all.
 */
public fun Modifier.focusBleed(padding: PaddingValues, bleed: Dp): Modifier {
    val extra = BleedPadding(padding, bleed, extraOnly = true)
    return layout { measurable, constraints ->
        val left = extra.calculateLeftPadding(layoutDirection).roundToPx()
        val right = extra.calculateRightPadding(layoutDirection).roundToPx()
        val top = extra.calculateTopPadding().roundToPx()
        val bottom = extra.calculateBottomPadding().roundToPx()
        val placeable = measurable.measure(constraints.offset(horizontal = left + right, vertical = top + bottom))
        val width = (placeable.width - left - right).coerceAtLeast(0)
        val height = (placeable.height - top - bottom).coerceAtLeast(0)
        layout(width, height) { placeable.place(-left, -top) }
    }
}

/**
 * Fixed chrome (chips, tabs, a header row) laid out right above an edge-to-edge scroller in the same parent
 * (designsystem-v2 §3.5a S7): drawn above the scroller on an opaque `background`, so the scroller's [focusBleed] area
 * and the content scrolled into it pass under the chrome instead of over it. Put it before any padding so the backing
 * covers the chrome's whole width.
 */
@Composable
public fun Modifier.scrollerChrome(): Modifier = zIndex(ChromeZ).background(TelvyTheme.colors.background)

private const val ChromeZ = 1f

@Immutable
private class BleedPadding(val padding: PaddingValues, val bleed: Dp, val extraOnly: Boolean) : PaddingValues {
    private fun side(value: Dp): Dp = if (extraOnly) max(0.dp, bleed - value) else max(value, bleed)

    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp =
        side(padding.calculateLeftPadding(layoutDirection))

    override fun calculateTopPadding(): Dp = side(padding.calculateTopPadding())

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp =
        side(padding.calculateRightPadding(layoutDirection))

    override fun calculateBottomPadding(): Dp = side(padding.calculateBottomPadding())

    override fun equals(other: Any?): Boolean =
        other is BleedPadding && other.padding == padding && other.bleed == bleed && other.extraOnly == extraOnly

    override fun hashCode(): Int = (padding.hashCode() * 31 + bleed.hashCode()) * 31 + extraOnly.hashCode()
}

/**
 * TV pivot (designsystem-v2 §3.5a P1): scrollers composed in [content] bring a focused item to [leading] from their
 * start on every focus move (Google TV style), clamped by the scroll range at both ends. Pair it with [pivotItem] on
 * the items so the pivot sees the item bounds, not the focus ring/glow-inflated request. Disabled ([enabled] false,
 * phone/desktop): the platform default (scroll only until visible).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
public fun TvPivot(leading: Dp, enabled: Boolean, content: @Composable () -> Unit) {
    if (!enabled) {
        content()
        return
    }
    val px = with(LocalDensity.current) { leading.toPx() }
    val spec = remember(px) { PivotBringIntoViewSpec(px) }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

@Stable
private class PivotBringIntoViewSpec(private val leading: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - leading

    override fun equals(other: Any?): Boolean = other is PivotBringIntoViewSpec && other.leading == leading

    override fun hashCode(): Int = leading.hashCode()
}

/**
 * Relays every bring-into-view request from inside this element as a request for the element's own bounds (when
 * [enabled]): a [TvPivot] scroller then pins the item itself (a card without its glow, a row with its header).
 */
public fun Modifier.pivotItem(enabled: Boolean = true): Modifier = if (enabled) this then PivotItemElement else this

private data object PivotItemElement : ModifierNodeElement<PivotItemNode>() {
    override fun create(): PivotItemNode = PivotItemNode()

    override fun update(node: PivotItemNode) = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "pivotItem"
    }
}

private class PivotItemNode : Modifier.Node(), BringIntoViewModifierNode {
    override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) {
        val own = requireLayoutCoordinates()
        bringIntoViewOfParent { if (own.isAttached) Rect(Offset.Zero, own.size.toSize()) else null }
    }
}
