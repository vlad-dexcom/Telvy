package tv.telvy.feature.channel

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import tv.telvy.core.designsystem.theme.TelvyTheme
import kotlin.math.max
import kotlin.math.roundToInt

/** The compact identity (small avatar + name) takes at most this share of the bar next to the tabs. */
private const val IdentityMaxWidth = 0.4f

/**
 * State of the Channel collapsing header (screens-restyle §3.7): [fraction] 0 = full header above the tabs, 1 = the
 * compact bar. It is read only in the layout/draw phase ([CollapsingChrome], [Modifier.chromeGap]), so a collapse
 * re-measures the grid but never recomposes it (tv-performance).
 */
@Stable
internal class HeaderCollapse(initial: Float = 0f) {
    var fraction: Float by mutableFloatStateOf(initial)
        private set

    /** On TV: focus is (or was last) in the grid rather than on the tabs. */
    var focusInGrid: Boolean by mutableStateOf(false)

    /** A pointer is down on the screen: changes wait for its release, so a clicked tab or card stays under it. */
    var pointerHeld: Boolean by mutableStateOf(false)
        private set

    /** Collapsible height in px, measured by [CollapsingChrome]. */
    internal var rangePx: Float = 0f

    private var job: Job? = null

    fun animateTo(target: Float, scope: CoroutineScope, spec: AnimationSpec<Float>) {
        job?.cancel()
        if (fraction == target) return
        job = scope.launch { animate(fraction, target, animationSpec = spec) { value, _ -> fraction = value } }
    }

    /** Phone/Desktop drags and wheel: collapse before the grid scrolls up, expand once it is back at its top. */
    val nestedScroll: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
            if (available.y < 0f) consume(available.y) else Offset.Zero

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
            if (available.y > 0f) consume(available.y) else Offset.Zero
    }

    private fun consume(dy: Float): Offset {
        val next = if (rangePx > 0f) (fraction - dy / rangePx).coerceIn(0f, 1f) else fraction
        if (next == fraction) return Offset.Zero
        job?.cancel()
        val used = (fraction - next) * rangePx
        fraction = next
        return Offset(0f, used)
    }

    /** Observes presses (without consuming them) for [pointerHeld]. */
    val pointerObserver: Modifier = Modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                pointerHeld = event.changes.any { it.pressed }
            }
        }
    }

    companion object {
        val Saver: Saver<HeaderCollapse, Float> = Saver(save = { it.fraction }, restore = { HeaderCollapse(it) })
    }
}

@Composable
internal fun rememberHeaderCollapse(): HeaderCollapse = rememberSaveable(saver = HeaderCollapse.Saver) {
    HeaderCollapse()
}

/**
 * Drives [collapse] from the shown tab's grid: collapsed while the grid is scrolled from its top (any device; covers
 * keyboard bring-into-view and restored positions) and, on TV, while focus is in the grid. With the TV pivot a
 * focused first line sits at scroll 0, so on TV the header expands only when focus is back on the tabs.
 */
@Composable
internal fun CollapseDriver(collapse: HeaderCollapse, gridState: LazyGridState, tv: Boolean) {
    val scope = rememberCoroutineScope()
    val motion = TelvyTheme.motion
    val spec = tween<Float>(motion.mediumMillis, easing = motion.standard)
    LaunchedEffect(collapse, gridState, tv) {
        snapshotFlow {
            val collapsed = gridState.canScrollBackward || (tv && collapse.focusInGrid)
            collapsed.takeUnless { collapse.pointerHeld }
        }
            .filterNotNull()
            .distinctUntilChanged()
            .collect { collapsed ->
                // Phone/Desktop at the grid top: a drag may hold the header partly collapsed; leave it there.
                if (collapsed || tv || collapse.fraction == 1f) {
                    collapse.animateTo(if (collapsed) 1f else 0f, scope, spec)
                }
            }
    }
}

/**
 * The full [header] above [tabs], collapsing into a bar: [inline] (TV, Desktop, Phone expanded) puts the compact
 * [identity] and the tabs on one line (the tabs slide right), otherwise the identity sits above the tabs. One layout
 * pass per frame from [HeaderCollapse.fraction]; the header slides out under a clip at the chrome's top edge only,
 * so the tabs' focus ring is never clipped.
 */
@Suppress("LongParameterList") // Three slots plus the state and the layout variant.
@Composable
internal fun CollapsingChrome(
    collapse: HeaderCollapse,
    inline: Boolean,
    header: @Composable () -> Unit,
    identity: @Composable () -> Unit,
    tabs: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = TelvyTheme.spacing
    Layout(contents = listOf(header, identity, tabs), modifier = modifier.clipTop()) { measurables, constraints ->
        val (headerM, identityM, tabsM) = measurables
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val gap = spacing.m.roundToPx()
        val headerP = headerM.first().measure(loose.copy(maxHeight = Constraints.Infinity))
        val identityMax = if (inline) (loose.maxWidth * IdentityMaxWidth).roundToInt() else loose.maxWidth
        val identityP = identityM.first().measure(loose.copy(maxWidth = identityMax))
        val tabsMax = if (inline) loose.maxWidth - identityP.width - gap else loose.maxWidth
        val tabsP = tabsM.first().measure(loose.copy(maxWidth = tabsMax.coerceAtLeast(0)))
        val stackGap = spacing.s.roundToPx()
        val bar = if (inline) max(tabsP.height, identityP.height) else identityP.height + stackGap + tabsP.height
        val expanded = headerP.height + gap + tabsP.height
        collapse.rangePx = (expanded - bar).coerceAtLeast(0).toFloat()
        val f = collapse.fraction
        val height = expanded - (collapse.rangePx * f).roundToInt()
        layout(constraints.maxWidth, height) {
            headerP.placeWithLayer(0, -((headerP.height + gap) * f).roundToInt()) { alpha = 1f - f }
            val tabsX = if (inline) ((identityP.width + gap) * f).roundToInt() else 0
            val tabsY = height - tabsP.height - if (inline) (bar - tabsP.height) / 2 else 0
            tabsP.place(tabsX, tabsY)
            val identityY = if (inline) {
                height - bar + (bar - identityP.height) / 2
            } else {
                height - tabsP.height - stackGap - identityP.height
            }
            identityP.placeWithLayer(0, identityY) { alpha = f }
        }
    }
}

/** The gap between the chrome and the grid: [expanded] → [collapsed] with the header (layout phase only). */
internal fun Modifier.chromeGap(collapse: HeaderCollapse, expanded: Dp, collapsed: Dp): Modifier =
    layout { measurable, _ ->
        val from = expanded.toPx()
        val height = (from + (collapsed.toPx() - from) * collapse.fraction).roundToInt()
        val placeable = measurable.measure(Constraints.fixed(0, height))
        layout(0, height) { placeable.place(0, 0) }
    }

/** Clips drawing above the top edge only (the sliding header), leaving the sides and bottom unclipped. */
private fun Modifier.clipTop(): Modifier = drawWithContent {
    clipRect(left = -size.width, top = 0f, right = size.width * 2, bottom = size.height * 2 + size.width) {
        this@drawWithContent.drawContent()
    }
}
