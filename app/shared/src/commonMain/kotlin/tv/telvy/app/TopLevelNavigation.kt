package tv.telvy.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.flow.collectLatest
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.NavigationLayout
import tv.telvy.core.designsystem.component.TelvyIndication
import tv.telvy.core.designsystem.component.TelvyMessage
import tv.telvy.core.designsystem.focus.DpadDirection
import tv.telvy.core.designsystem.focus.dpadFocusTrap
import tv.telvy.core.designsystem.focus.focusHighlight
import tv.telvy.core.designsystem.input.InputMode
import tv.telvy.core.designsystem.input.LocalInputMode
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.nav_home
import tv.telvy.core.resources.nav_library
import tv.telvy.core.resources.nav_search
import tv.telvy.core.resources.nav_settings
import tv.telvy.core.ui.TelvyIcon

private val SideMenuWidth = 240.dp
private val RailWidth = 96.dp
private val BottomBarHeight = 56.dp

/** Touch target of a bottom-bar item (navigation-restyle AC-3); the bar's remaining 8dp is its vertical inset. */
private val BottomBarItemHeight = 48.dp
private val DrawerCollapsedWidth = 72.dp
private val DrawerExpandedWidth = SideMenuWidth
private val IconSize = 24.dp
private val TvDrawerIconSize = 32.dp

/** The bottom-bar indicator spans the icon plate: the icon plus `spacing.m` on each side. */
private val IconPlateWidth = 56.dp

/** Directional entries that land on the selected item (§3.4); `requestFocus()` and clicks enter with `Enter`. */
private val DirectionalEntries = setOf(FocusDirection.Left, FocusDirection.Right, FocusDirection.Up, FocusDirection.Down)

internal fun navigationTestTag(layout: NavigationLayout): String = "top-level-navigation-${layout.name}"

internal fun navigationItemTestTag(destination: TopLevelDestination): String = "nav-item-${destination.name}"

internal fun navigationIndicatorTestTag(destination: TopLevelDestination): String =
    "nav-indicator-${destination.name}"

internal const val NavigationDrawerPanelTestTag: String = "top-level-navigation-drawer-panel"

/** The [TelvyIcon] a navigation item draws, exposed in semantics for tests (merged into the item; AC-2, AC-23). */
internal val NavigationIconKey: SemanticsPropertyKey<TelvyIcon> = SemanticsPropertyKey("NavigationIcon")

internal val TopLevelDestination.label: StringResource
    get() = when (this) {
        TopLevelDestination.Home -> Res.string.nav_home
        TopLevelDestination.Search -> Res.string.nav_search
        TopLevelDestination.Library -> Res.string.nav_library
        TopLevelDestination.Settings -> Res.string.nav_settings
    }

/** Outlined icon of an unselected item (navigation-restyle §3.6). */
internal val TopLevelDestination.icon: TelvyIcon
    get() = when (this) {
        TopLevelDestination.Home -> TelvyIcon.Home
        TopLevelDestination.Search -> TelvyIcon.Search
        TopLevelDestination.Library -> TelvyIcon.Library
        TopLevelDestination.Settings -> TelvyIcon.Settings
    }

/** Filled icon of the selected item (navigation-restyle §3.6). */
internal val TopLevelDestination.selectedIcon: TelvyIcon
    get() = when (this) {
        TopLevelDestination.Home -> TelvyIcon.HomeFilled
        TopLevelDestination.Search -> TelvyIcon.SearchFilled
        TopLevelDestination.Library -> TelvyIcon.LibraryFilled
        TopLevelDestination.Settings -> TelvyIcon.SettingsFilled
    }

private enum class ItemStyle { BottomBar, Rail, SideMenu, Drawer }

/**
 * One focusable item per destination (icon + label) as a bottom bar, rail or side menu or — when [collapsible] and
 * [layout] is [NavigationLayout.SideMenu] — a collapsed TV drawer that expands over the content while it holds focus
 * (navigation-restyle §3). Selected = 3dp `primary` indicator + gold label and filled icon; focused (Remote only) =
 * the v2 ring + `surfaceActive` fill. Items form a focus group that keeps focus at its ends; a D-pad/arrow entry
 * from outside lands on the selected item, and Right from a vertical layout moves to [contentFocusRequester]. With
 * [focusSelectedOnStart] (TV, Desktop) the selected item is focused once it is known if it returns true then.
 */
@Composable
internal fun TopLevelNavigation(
    layout: NavigationLayout,
    selected: TopLevelDestination?,
    onSelect: (TopLevelDestination) -> Unit,
    modifier: Modifier = Modifier,
    focusSelectedOnStart: (() -> Boolean)? = null,
    collapsible: Boolean = false,
    contentFocusRequester: FocusRequester? = null,
) {
    val requesters = remember { TopLevelDestination.entries.associateWith { FocusRequester() } }
    if (focusSelectedOnStart != null && selected != null) {
        LaunchedEffect(Unit) { if (focusSelectedOnStart()) requesters.getValue(selected).requestFocus() }
    }
    val currentSelected by rememberUpdatedState(selected)
    val vertical = layout != NavigationLayout.BottomBar
    val drawer = collapsible && layout == NavigationLayout.SideMenu
    val style = when {
        drawer -> ItemStyle.Drawer
        layout == NavigationLayout.BottomBar -> ItemStyle.BottomBar
        layout == NavigationLayout.NavigationRail -> ItemStyle.Rail
        else -> ItemStyle.SideMenu
    }
    val drawerState = remember { DrawerState() }
    if (drawer) DrawerAnimation(drawerState)
    val labelAlpha: () -> Float = if (drawer) drawerState::labelAlpha else FullAlpha
    val item: @Composable (TopLevelDestination, Modifier) -> Unit = { destination, itemModifier ->
        NavigationItem(
            destination = destination,
            selected = destination == selected,
            onClick = { onSelect(destination) },
            style = style,
            labelAlpha = labelAlpha,
            modifier = itemModifier
                .focusRequester(requesters.getValue(destination))
                .focusProperties { if (vertical && contentFocusRequester != null) right = contentFocusRequester },
        )
    }
    val spacing = TelvyTheme.spacing
    val colors = TelvyTheme.colors
    val container = modifier
        .testTag(navigationTestTag(layout))
        .then(if (drawer) Modifier.zIndex(1f).onFocusChanged { drawerState.expanded = it.hasFocus } else Modifier)
        .selectableGroup()
        .focusProperties {
            onEnter = {
                val target = currentSelected
                if (requestedFocusDirection in DirectionalEntries && target != null) {
                    requesters.getValue(target).requestFocus()
                }
            }
        }
        .focusGroup()
    when {
        layout == NavigationLayout.BottomBar -> {
            val hairline = TelvyTheme.strokes.hairline
            Row(
                modifier = container
                    .dpadFocusTrap(DpadDirection.Left, DpadDirection.Right)
                    .fillMaxWidth()
                    .height(BottomBarHeight)
                    .background(colors.surfaceLow)
                    .drawBehind { drawRect(colors.outline, size = Size(size.width, hairline.toPx())) }
                    .padding(horizontal = spacing.s, vertical = (BottomBarHeight - BottomBarItemHeight) / 2),
                horizontalArrangement = Arrangement.spacedBy(spacing.s),
            ) {
                TopLevelDestination.entries.forEach { item(it, Modifier.weight(1f).fillMaxHeight()) }
            }
        }
        drawer -> Box(
            modifier = container
                .dpadFocusTrap(DpadDirection.Up, DpadDirection.Down)
                .fillMaxHeight()
                .width(DrawerCollapsedWidth),
        ) {
            DrawerPanel(drawerState) { TopLevelDestination.entries.forEach { item(it, Modifier.fillMaxWidth()) } }
        }
        else -> Column(
            modifier = container
                .dpadFocusTrap(DpadDirection.Up, DpadDirection.Down)
                .fillMaxHeight()
                .width(if (layout == NavigationLayout.SideMenu) SideMenuWidth else RailWidth)
                .background(colors.surfaceLow)
                .padding(spacing.s),
            verticalArrangement = Arrangement.spacedBy(spacing.s),
        ) {
            TopLevelDestination.entries.forEach { item(it, Modifier.fillMaxWidth()) }
        }
    }
}

private val FullAlpha: () -> Float = { 1f }

/**
 * TV drawer state (§3.4): [expanded] follows the navigation group's focus and switches the panel's layout width;
 * [progress] (0 = collapsed, 1 = expanded) is read only in the draw phase.
 */
@Stable
private class DrawerState {
    var expanded by mutableStateOf(false)
    var reduced by mutableStateOf(false)
    val progress = Animatable(0f)

    /** Drawn reveal fraction; snaps with reduced motion (M4). */
    fun fraction(): Float = if (reduced) (if (expanded) 1f else 0f) else progress.value

    /** Labels fade in with the reveal and disappear at once on collapse. */
    fun labelAlpha(): Float = if (expanded) fraction() else 0f
}

@Composable
private fun DrawerAnimation(state: DrawerState) {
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
private fun DrawerPanel(state: DrawerState, items: @Composable () -> Unit) {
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

@Suppress("LongMethod") // One item, four anatomies (§3.3).
@Composable
private fun NavigationItem(
    destination: TopLevelDestination,
    selected: Boolean,
    onClick: () -> Unit,
    style: ItemStyle,
    labelAlpha: () -> Float,
    modifier: Modifier = Modifier,
) {
    val colors = TelvyTheme.colors
    val spacing = TelvyTheme.spacing
    val shape = TelvyTheme.shapes.medium
    val remote = LocalInputMode.current == InputMode.Remote
    var focused by remember { mutableStateOf(false) }
    // Read only in draw: focus changes repaint the item, they never recompose or relayout it (§3.3).
    val contentColor: () -> Color = {
        when {
            selected -> colors.primary
            focused && remote -> colors.onSurface
            else -> colors.onSurfaceVariant
        }
    }
    val icon = if (selected) destination.selectedIcon else destination.icon
    val label = stringResource(destination.label)
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .testTag(navigationItemTestTag(destination))
            .onFocusChanged { focused = it.isFocused }
            .focusHighlight(shape, focusedScale = 1f)
            .clip(shape)
            .drawBehind { if (focused && remote) drawRect(colors.surfaceActive) }
            .selectable(
                selected = selected,
                role = Role.Tab,
                interactionSource = interactionSource,
                indication = TelvyIndication(colors.onSurface, TelvyTheme.states),
                onClick = onClick,
            )
            .then(if (style == ItemStyle.BottomBar) Modifier else Modifier.heightIn(min = BottomBarItemHeight)),
    ) {
        val iconSize = if (style == ItemStyle.Drawer) TvDrawerIconSize else IconSize
        val iconContent: @Composable () -> Unit = { NavigationIcon(icon, iconSize, contentColor) }
        val labelStyle = when (style) {
            ItemStyle.BottomBar, ItemStyle.Rail -> TelvyTheme.typography.labelMedium
            ItemStyle.SideMenu, ItemStyle.Drawer -> TelvyTheme.typography.labelLarge
        }
        when (style) {
            ItemStyle.BottomBar, ItemStyle.Rail -> Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = spacing.xs, vertical = if (style == ItemStyle.Rail) spacing.s else 0.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                iconContent()
                NavigationLabel(label, labelStyle, contentColor)
            }
            ItemStyle.SideMenu, ItemStyle.Drawer -> Row(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxWidth()
                    // Drawer: the 32dp icon is centred in the collapsed 56dp item; the label then gets no width.
                    .padding(horizontal = if (style == ItemStyle.Drawer) spacing.s + spacing.xs else spacing.m),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                iconContent()
                Spacer(Modifier.width(spacing.m))
                NavigationLabel(
                    label,
                    labelStyle,
                    contentColor,
                    Modifier.weight(1f).then(
                        if (style == ItemStyle.Drawer) Modifier.graphicsLayer { alpha = labelAlpha() } else Modifier,
                    ),
                )
            }
        }
        if (selected) SelectedIndicator(destination, topEdge = style == ItemStyle.BottomBar)
    }
}

/** Decorative icon (no semantics of its own besides [NavigationIconKey]) tinted by [color] in the draw phase. */
@Composable
private fun NavigationIcon(icon: TelvyIcon, size: Dp, color: () -> Color) {
    TelvyIcon(
        icon = icon,
        contentDescription = null,
        size = size,
        modifier = Modifier
            .semantics { this[NavigationIconKey] = icon }
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                drawRect(color(), blendMode = BlendMode.SrcIn)
            },
    )
}

@Composable
private fun NavigationLabel(text: String, style: TextStyle, color: () -> Color, modifier: Modifier = Modifier) {
    BasicText(
        text = text,
        modifier = modifier,
        style = style,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        color = color,
    )
}

/** 3dp `primary` bar: on the top edge, as wide as the icon plate (bottom bar), else on the start edge. */
@Composable
private fun BoxScope.SelectedIndicator(destination: TopLevelDestination, topEdge: Boolean) {
    val thickness = TelvyTheme.strokes.indicator
    val color = TelvyTheme.colors.primary
    val shape = TelvyTheme.shapes.pill
    if (topEdge) {
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .testTag(navigationIndicatorTestTag(destination))
                .size(IconPlateWidth, thickness)
                .background(color, shape),
        )
    } else {
        Box(Modifier.matchParentSize().padding(vertical = TelvyTheme.spacing.s)) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .testTag(navigationIndicatorTestTag(destination))
                    .width(thickness)
                    .fillMaxHeight()
                    .background(color, shape),
            )
        }
    }
}

/** Temporary destination content until `features-public` adds the real screens. */
@Composable
internal fun PlaceholderScreen(destination: TopLevelDestination, modifier: Modifier = Modifier) {
    TelvyMessage(text = stringResource(destination.label), modifier = modifier)
}
