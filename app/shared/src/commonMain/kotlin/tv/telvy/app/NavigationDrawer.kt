package tv.telvy.app

import androidx.compose.ui.unit.max
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.ui.component.ModalStack
import tv.telvy.core.ui.component.ScreenBackHandler

/** Layout width of the TV drawer's navigation node, and of its panel while collapsed (navigation-restyle §3.4). */
internal val DrawerCollapsedWidth = 72.dp

/** Panel width while the drawer holds focus. */
internal val DrawerExpandedWidth = 240.dp

/**
 * Alpha of the scrim colour (`colors.scrim` at this alpha) from the window's start edge to the expanded drawer's end
 * edge (240dp), under the rail and the items (navigation-restyle §3.8, user decision 2026-12-01: no panel background).
 * Chosen for the worst case of white content under the items: labels (`onSurfaceVariant`, `primary`) keep ≥ 8:1 and
 * the `focusRing` ≥ 4:1 (the suggested 0.72 left the ring at 2.4:1).
 */
internal const val DrawerScrimStartAlpha: Float = 0.88f

/** Alpha of the scrim colour at the scaffold's end edge; linear from [DrawerScrimStartAlpha] at 240dp. */
internal const val DrawerScrimEndAlpha: Float = 0.08f

/**
 * TV drawer state (§3.4): [expanded] follows the navigation group's focus and switches the panel's layout width;
 * [progress] (0 = collapsed, 1 = expanded) is read only in the draw phase.
 */
@Stable
internal class DrawerState {
    var expanded by mutableStateOf(false)
    var reduced by mutableStateOf(false)
    val progress = Animatable(0f)

    /** Width offered to the navigation node by `AdaptiveScaffold`'s Row in px: the scrim's end (set on resize). */
    var scaffoldWidth by mutableIntStateOf(0)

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
 * The modal drawer's only background (navigation-restyle §3.8): a horizontal gradient of the `colors.scrim` colour over
 * the whole scaffold, drawn by the 72dp navigation node below its items and outside its own bounds. Flat at
 * [DrawerScrimStartAlpha] from the window's start edge to the expanded edge (240dp), then linear to
 * [DrawerScrimEndAlpha] at the scaffold's end. Its `Brush` is cached and rebuilt only when the node or scaffold size
 * changes. Each frame draws one rectangle with the reveal fraction as alpha and allocates nothing; nothing is drawn at
 * fraction 0. No `graphicsLayer` here: a layer that draws outside its own bounds doubled the drawer's jank on a TV
 * emulator. Not drawn while a [ModalStack] layer is open: a destination's dialog is drawn inside the content, below
 * this node, and takes focus, so the drawer is closing anyway. Apply before the node's width: it records the width
 * offered by the scaffold's Row.
 */
internal fun Modifier.drawerScrim(state: DrawerState, scrim: Color, modals: ModalStack): Modifier = this
    .layout { measurable, constraints ->
        if (constraints.hasBoundedWidth && state.scaffoldWidth != constraints.maxWidth) {
            state.scaffoldWidth = constraints.maxWidth
        }
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
    .drawWithCache {
        val end = state.scaffoldWidth.toFloat()
        val flat = (DrawerExpandedWidth.toPx() / end).coerceIn(0f, 1f)
        val brush = Brush.horizontalGradient(
            0f to scrim.copy(alpha = DrawerScrimStartAlpha),
            flat to scrim.copy(alpha = DrawerScrimStartAlpha),
            1f to scrim.copy(alpha = DrawerScrimEndAlpha),
            startX = 0f,
            endX = end,
            tileMode = TileMode.Clamp,
        )
        onDrawWithContent {
            val fraction = state.fraction()
            if (fraction > 0f && end > 0f && !modals.isOpen) {
                drawRect(brush, size = Size(end, size.height), alpha = fraction)
            }
            drawContent()
        }
    }

/**
 * The drawer panel: laid out 72dp collapsed / 240dp expanded from the start of the 72dp navigation node, overflowing
 * it over the content (one relayout per focus change, never of the content). It has no background of its own (§3.8:
 * the items sit on the scrim, or on the window background while collapsed); the clip of the items follows the reveal
 * in the draw phase only (designsystem-v2 M2).
 */
@Composable
internal fun DrawerPanel(state: DrawerState, items: @Composable () -> Unit) {
    val spacing = TelvyTheme.spacing
    val safe = LocalAdaptiveInfo.current.contentPadding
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
                // Horizontal reveal only: never clip the focus ring above/below the first and last items.
                clipRect(left = 0f, top = -size.height, right = width, bottom = 2 * size.height) {
                    this@drawWithContent.drawContent()
                }
            }
            // The items start inside the 27dp top/bottom safe area (navigation-restyle §3.8).
            .padding(horizontal = spacing.s, vertical = max(spacing.s, safe.calculateTopPadding())),
        verticalArrangement = Arrangement.spacedBy(spacing.s),
    ) {
        items()
    }
}

/**
 * Close and select rules of the modal TV drawer (navigation-restyle §3.8). Every trigger moves focus (the drawer stays
 * "expanded ⇔ it holds focus"): [close] returns focus to the content element focused before entering (as Right),
 * and keeps it on the item when the content has nothing focusable. UI-thread state, plain fields.
 */
internal class ModalDrawer {
    var content: FocusRequester? = null
    var state: DrawerState? = null
    var scope: CoroutineScope? = null
    private var backPressed = false
    private var selectFocus: Job? = null

    /** Back, Right-like: focus to the content (horizontal restore); false when the content has nothing focusable. */
    fun close(): Boolean = runCatching { content?.requestFocus(FocusDirection.Right) == true }.getOrDefault(false)

    /**
     * Key path (Desktop has no drawer; Android before 16): Back KeyDown is consumed while the drawer holds focus and
     * the matching KeyUp closes it, so a held Back closes once and the root's `EscapeToBack` never sees the press.
     */
    fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.key != Key.Back) return false
        return when (event.type) {
            KeyEventType.KeyDown -> {
                backPressed = true
                true
            }
            KeyEventType.KeyUp -> backPressed.also {
                if (it) close()
                backPressed = false
            }
            else -> false
        }
    }

    fun onFocusLeft() {
        backPressed = false
    }

    /**
     * Select: the selected destination closes the drawer like Right (no navigation, the back stack entry stays).
     * Another destination navigates; once it is shown ([awaitShown]) and had [FallbackFocusFrames] to take its own
     * initial focus, the content's default entry is focused if focus is still in the drawer (never a restore of the
     * destination that was left: `Enter`, AC-22). If nothing there is focusable, focus stays on the item.
     */
    fun select(
        destination: TopLevelDestination,
        selected: TopLevelDestination?,
        onSelect: (TopLevelDestination) -> Unit,
        awaitShown: suspend (TopLevelDestination) -> Unit,
    ) {
        if (destination == selected) {
            close()
            return
        }
        onSelect(destination)
        selectFocus?.cancel()
        selectFocus = scope?.launch {
            awaitShown(destination)
            repeat(FallbackFocusFrames) { withFrameNanos { } }
            if (state?.expanded == true) {
                runCatching { content?.requestFocus(FocusDirection.Enter) }
            }
        }
    }
}

/**
 * Platform path (Android 16+, targetSdk ≥ 36): while expanded the drawer is a screen Back step. Composed only while
 * expanded, so it is registered last and runs before any other screen step (ModalStack → drawer → screen steps →
 * NavHost, `PlatformBackHandler`). Its own scope: opening and closing recomposes only this.
 */
@Composable
internal fun DrawerBackHandler(state: DrawerState, close: () -> Boolean) {
    if (state.expanded) ScreenBackHandler { close() }
}
