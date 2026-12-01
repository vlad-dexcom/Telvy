package tv.telvy.core.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.focusBleed
import tv.telvy.core.designsystem.focus.withFocusBleed
import tv.telvy.core.designsystem.theme.ElevationLevel
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.telvyElevation
import kotlin.time.Duration

private val SidePanelWidth = 360.dp
private const val BottomSheetMaxHeight = 0.6f
private val HandleWidth = 32.dp
private val HandleHeight = 4.dp

/** Distance the sheet slides in from its edge on enter (alpha/translation only, never layout). */
private val SlideDistance = 24.dp

/**
 * Non-full-screen modal panel inside a [BoxScope] (screens-restyle §3.1), geometry of the player menu: a side panel
 * flush with the end edge at full height (width 360 dp plus the end inset of [contentPadding], `shapes.large`; on TV
 * only its start corners are rounded, like the Google TV system panels), whose content is inset by [contentPadding]
 * (TV: 27dp top/bottom, 48dp end, `spacing.l` start; screens-restyle §3.1a) or a bottom sheet (full width,
 * top corners `shapes.large`, max 60 % of the height, a non-interactive 32×4 dp handle in `outlineStrong`); both
 * `telvyElevation(Level3)`. [scrim] draws `colors.scrim` over the rest of the parent (off for panels over video; the
 * parent still gets no pointer input). Same focus, key-blocking, focus-retention and Back rules as [TelvyDialog]
 * (without an input guard); [defaultFocus] is required for the same reason. Scrolls vertically
 * (`focusBleed(vertical = true)`); the focused child is brought into view. [modifier] applies to the panel.
 * [contentPadding] defaults to the overscan padding of [LocalAdaptiveInfo]; a parent that is already inside it (e.g.
 * a settings pane) passes zero.
 */
@Suppress("LongParameterList", "LongMethod") // Signature of §3.1 plus contentPadding (spec updated).
@Composable
public fun BoxScope.TelvySheet(
    title: String?,
    defaultFocus: FocusRequester,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    placement: TelvySheetPlacement = LocalAdaptiveInfo.current.sheetPlacement(),
    scrim: Boolean = true,
    contentPadding: PaddingValues = LocalAdaptiveInfo.current.contentPadding,
    content: @Composable ColumnScope.() -> Unit,
) {
    val spacing = TelvyTheme.spacing
    val large = TelvyTheme.shapes.large
    val motion = TelvyTheme.motion
    val slide = remember { Animatable(if (motion.reduced) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (!motion.reduced) slide.animateTo(0f, tween(motion.mediumMillis, easing = motion.decelerate))
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val tv = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
    ModalLayer(
        paneTitle = title,
        defaultFocus = defaultFocus,
        onDismissRequest = onDismissRequest,
        dismissOnBack = true,
        inputGuard = Duration.ZERO,
        onUserInput = null,
        scrim = scrim,
        modifier = Modifier.matchParentSize(),
    ) {
        val direction = LocalLayoutDirection.current
        val side = placement == TelvySheetPlacement.SidePanel
        val end = contentPadding.calculateEndPadding(direction)
        val panel = when (placement) {
            TelvySheetPlacement.SidePanel ->
                Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(SidePanelWidth + end)
                    .graphicsLayer { translationX = slide.value * SlideDistance.toPx() * if (rtl) -1 else 1 }
                    .telvyElevation(ElevationLevel.Level3, if (tv) large.startOnly() else large)
            TelvySheetPlacement.BottomSheet ->
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(contentPadding)
                    .fillMaxWidth()
                    .maxHeightFraction(BottomSheetMaxHeight)
                    .graphicsLayer { translationY = slide.value * SlideDistance.toPx() }
                    .telvyElevation(ElevationLevel.Level3, large.topOnly())
        }
        Column(panel.then(modifier)) {
            if (placement == TelvySheetPlacement.BottomSheet) {
                Box(
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = spacing.s)
                        .size(HandleWidth, HandleHeight)
                        .background(TelvyTheme.colors.outlineStrong, TelvyTheme.shapes.pill),
                )
            }
            // Side panel: the safe area is inside the panel (top/bottom and end); the bottom sheet keeps it outside.
            val inner = if (side) {
                PaddingValues(
                    top = contentPadding.calculateTopPadding(),
                    bottom = contentPadding.calculateBottomPadding(),
                )
            } else {
                PaddingValues()
            }
            Column(
                Modifier
                    .focusBleed(inner, FocusBleed)
                    .verticalScroll(rememberScrollState())
                    .padding(inner.withFocusBleed(FocusBleed))
                    .padding(
                        start = if (side && tv) spacing.l else spacing.m,
                        end = if (side) max(spacing.m, end) else spacing.m,
                    ),
                verticalArrangement = Arrangement.spacedBy(spacing.s),
            ) {
                if (title != null) {
                    TelvyText(
                        title,
                        style = TelvyTheme.typography.titleLarge,
                        color = TelvyTheme.colors.onSurface,
                        modifier = Modifier.padding(horizontal = spacing.s).semantics { heading() },
                    )
                }
                content()
            }
        }
    }
}

private fun Shape.topOnly(): Shape =
    (this as? CornerBasedShape)?.copy(bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp)) ?: this

private fun Shape.startOnly(): Shape =
    (this as? CornerBasedShape)?.copy(topEnd = CornerSize(0.dp), bottomEnd = CornerSize(0.dp)) ?: this

/** Caps the height at [fraction] of the incoming max height (layout only; the content keeps its own size). */
private fun Modifier.maxHeightFraction(fraction: Float): Modifier = layout { measurable, constraints ->
    val max = if (constraints.hasBoundedHeight) (constraints.maxHeight * fraction).toInt() else constraints.maxHeight
    val placeable = measurable.measure(constraints.copy(minHeight = minOf(constraints.minHeight, max), maxHeight = max))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}
