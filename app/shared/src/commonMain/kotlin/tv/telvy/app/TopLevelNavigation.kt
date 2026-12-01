package tv.telvy.app

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.NavigationLayout
import tv.telvy.core.designsystem.component.TelvyMessage
import tv.telvy.core.designsystem.focus.DpadDirection
import tv.telvy.core.designsystem.focus.dpadFocusTrap
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.nav_home
import tv.telvy.core.resources.nav_library
import tv.telvy.core.resources.nav_search
import tv.telvy.core.resources.nav_settings
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.component.LocalModalOpen
import tv.telvy.feature.auth.AccountEntryState

private val SideMenuWidth = 240.dp
private val RailWidth = 96.dp
private val BottomBarHeight = 56.dp

/** Directional entries that land on the selected item (§3.4); `requestFocus()` and clicks enter with `Enter`. */
private val DirectionalEntries =
    setOf(FocusDirection.Left, FocusDirection.Right, FocusDirection.Up, FocusDirection.Down)

internal fun navigationTestTag(layout: NavigationLayout): String = "top-level-navigation-${layout.name}"

internal fun navigationItemTestTag(destination: TopLevelDestination): String = "nav-item-${destination.name}"

internal fun navigationIndicatorTestTag(destination: TopLevelDestination): String =
    "nav-indicator-${destination.name}"

internal const val NavigationDrawerPanelTestTag: String = "top-level-navigation-drawer-panel"

/** The account entry (account-switcher §3.2). */
internal const val NavigationAccountTestTag: String = "nav-account"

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

/**
 * One focusable item per destination (icon + label) as a bottom bar, rail or side menu or — when [collapsible] and
 * [layout] is [NavigationLayout.SideMenu] — a collapsed TV drawer that expands over the content while it holds focus
 * (navigation-restyle §3). Selected = 3dp `primary` indicator + gold label and filled icon; focused (Remote only) =
 * the v2 ring + `surfaceActive` fill. Items form a focus group that keeps focus at its ends; a D-pad/arrow entry
 * from outside lands on the selected item, and Right from a vertical layout moves to [contentFocusRequester]. With
 * [focusSelectedOnStart] (TV, Desktop) the selected item is focused once it is known if it returns true then.
 * A non-null [account] adds the account entry as the first item of the rail, side menu or drawer, outside the
 * destinations' selectable group (account-switcher §3.2); the bottom bar never shows it. [accountFocusRequester]
 * focuses it (focus returns there when the picker closes).
 */
// Parameters fixed by the specs (navigation-restyle §3.2, account-switcher §3.2); one body for the four layouts.
@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
@Composable
internal fun TopLevelNavigation(
    layout: NavigationLayout,
    selected: TopLevelDestination?,
    onSelect: (TopLevelDestination) -> Unit,
    modifier: Modifier = Modifier,
    focusSelectedOnStart: (() -> Boolean)? = null,
    collapsible: Boolean = false,
    contentFocusRequester: FocusRequester? = null,
    account: AccountEntryState? = null,
    onAccountClick: () -> Unit = {},
    onAccountMenu: () -> Unit = {},
    accountFocusRequester: FocusRequester? = null,
    awaitShown: suspend (TopLevelDestination) -> Unit = {},
    appHasFocus: () -> Boolean = { true },
) {
    val requesters = remember { TopLevelDestination.entries.associateWith { FocusRequester() } }
    if (focusSelectedOnStart != null && selected != null) {
        LaunchedEffect(Unit) { if (focusSelectedOnStart()) requesters.getValue(selected).requestFocus() }
    }
    val currentSelected by rememberUpdatedState(selected)
    val style = itemStyle(layout, collapsible)
    val drawer = style == ItemStyle.Drawer
    val drawerState = remember { DrawerState() }
    if (drawer) DrawerAnimation(drawerState)
    val rightTarget = contentFocusRequester.takeIf { layout != NavigationLayout.BottomBar }
    val modal = remember { ModalDrawer() }
    modal.content = contentFocusRequester
    modal.state = drawerState
    if (drawer) {
        modal.scope = rememberCoroutineScope()
        DrawerBackHandler(drawerState, modal::close)
    }
    val currentOnSelect by rememberUpdatedState(onSelect)
    val currentAwaitShown by rememberUpdatedState(awaitShown)
    val item: @Composable (TopLevelDestination, Modifier) -> Unit = { destination, itemModifier ->
        NavigationItem(
            destination = destination,
            selected = destination == selected,
            onClick = {
                if (drawer) {
                    modal.select(destination, currentSelected, currentOnSelect, currentAwaitShown)
                } else {
                    onSelect(destination)
                }
            },
            style = style,
            labelAlpha = if (drawer) drawerState::labelAlpha else FullAlpha,
            modifier = itemModifier
                .focusRequester(requesters.getValue(destination))
                .focusProperties { if (rightTarget != null) right = rightTarget },
        )
    }
    val ownAccountRequester = remember { FocusRequester() }
    // The account entry, then the destinations in their own selectable group (spaced like the items before).
    val items: @Composable () -> Unit = {
        if (account != null) {
            AccountEntry(
                account,
                onAccountClick,
                onAccountMenu,
                style,
                drawerState,
                Modifier.focusRequester(accountFocusRequester ?: ownAccountRequester),
                rightTarget,
            )
        }
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s)) {
            TopLevelDestination.entries.forEach { item(it, Modifier.fillMaxWidth()) }
        }
    }
    val container = modifier
        .testTag(navigationTestTag(layout))
        .then(
            if (drawer) {
                Modifier.zIndex(1f)
                    .onFocusChanged {
                        drawerState.expanded = it.hasFocus
                        if (!it.hasFocus) modal.onFocusLeft()
                    }
                    .onKeyEvent(modal::onKeyEvent)
            } else {
                Modifier
            },
        )
        .enterOnSelected(
            selected = { currentSelected?.let(requesters::getValue) },
            // §3.8: Android enters the window's first focusable when a focused node goes away; never the drawer.
            refuseDirectional = { drawer && !appHasFocus() },
        )
    when (style) {
        ItemStyle.BottomBar -> BottomBar(item, container.selectableGroup())
        ItemStyle.Drawer -> Box(
            modifier = container
                .dpadFocusTrap(DpadDirection.Up, DpadDirection.Down)
                .drawerScrim(drawerState, TelvyTheme.colors.scrim, LocalModalOpen.current)
                .fillMaxHeight()
                .width(DrawerCollapsedWidth),
        ) {
            DrawerPanel(drawerState, items)
        }
        ItemStyle.Rail, ItemStyle.SideMenu -> Column(
            modifier = container
                .dpadFocusTrap(DpadDirection.Up, DpadDirection.Down)
                .fillMaxHeight()
                .width(if (style == ItemStyle.SideMenu) SideMenuWidth else RailWidth)
                .background(TelvyTheme.colors.surfaceLow)
                .padding(TelvyTheme.spacing.s),
            verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
        ) {
            items()
        }
    }
}

@Suppress("LongParameterList") // The entry's state and actions plus the navigation's layout state.
@Composable
private fun AccountEntry(
    account: AccountEntryState,
    onClick: () -> Unit,
    onMenu: () -> Unit,
    style: ItemStyle,
    drawerState: DrawerState,
    modifier: Modifier,
    rightTarget: FocusRequester?,
) {
    AccountNavigationItem(
        state = account,
        onClick = onClick,
        onMenu = onMenu,
        style = style,
        labelAlpha = if (style == ItemStyle.Drawer) drawerState::labelAlpha else FullAlpha,
        modifier = modifier
            .fillMaxWidth()
            .focusProperties { if (rightTarget != null) right = rightTarget },
    )
}

/**
 * Directional entries from outside the group land on the item of [selected] (§3.4); `requestFocus()` and clicks
 * enter with `Enter` and keep their target (AC-20). [refuseDirectional] cancels a directional entry (the TV drawer
 * while nothing in the app holds focus, navigation-restyle §3.8).
 */
private fun Modifier.enterOnSelected(
    selected: () -> FocusRequester?,
    refuseDirectional: () -> Boolean,
): Modifier = focusProperties {
    onEnter = {
        val target = selected()
        when {
            requestedFocusDirection !in DirectionalEntries -> Unit
            refuseDirectional() -> cancelFocusChange()
            target != null -> target.requestFocus()
        }
    }
}.focusGroup()

private fun itemStyle(layout: NavigationLayout, collapsible: Boolean): ItemStyle = when (layout) {
    NavigationLayout.BottomBar -> ItemStyle.BottomBar
    NavigationLayout.NavigationRail -> ItemStyle.Rail
    NavigationLayout.SideMenu -> if (collapsible) ItemStyle.Drawer else ItemStyle.SideMenu
}

/** Opaque 56dp bar with a hairline top edge; no blur, no shadow (§3.3). */
@Composable
private fun BottomBar(item: @Composable (TopLevelDestination, Modifier) -> Unit, modifier: Modifier = Modifier) {
    val colors = TelvyTheme.colors
    val spacing = TelvyTheme.spacing
    val hairline = TelvyTheme.strokes.hairline
    Row(
        modifier = modifier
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

private val FullAlpha: () -> Float = { 1f }

/** Temporary destination content until `features-public` adds the real screens. */
@Composable
internal fun PlaceholderScreen(destination: TopLevelDestination, modifier: Modifier = Modifier) {
    TelvyMessage(text = stringResource(destination.label), modifier = modifier)
}
