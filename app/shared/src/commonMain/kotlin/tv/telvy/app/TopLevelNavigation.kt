package tv.telvy.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.NavigationLayout
import tv.telvy.core.designsystem.component.TelvyMessage
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.DpadDirection
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.dpadFocusTrap
import tv.telvy.core.designsystem.focus.focusHighlight
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.nav_home
import tv.telvy.core.resources.nav_library
import tv.telvy.core.resources.nav_search
import tv.telvy.core.resources.nav_settings

private val SideMenuWidth = 240.dp
private val RailWidth = 96.dp

internal fun navigationTestTag(layout: NavigationLayout): String = "top-level-navigation-${layout.name}"

internal fun navigationItemTestTag(destination: TopLevelDestination): String = "nav-item-${destination.name}"

internal val TopLevelDestination.label: StringResource
    get() = when (this) {
        TopLevelDestination.Home -> Res.string.nav_home
        TopLevelDestination.Search -> Res.string.nav_search
        TopLevelDestination.Library -> Res.string.nav_library
        TopLevelDestination.Settings -> Res.string.nav_settings
    }

/**
 * One focusable item per destination (text labels, no icons) as a bottom bar, rail or side menu. Items form a
 * `dpadFocusGroup` that keeps focus at its ends; with [focusSelectedOnStart] (TV, Desktop) the selected item is
 * focused once it is known, so the remote/keyboard works without pointer input, unless [contentHasFocus] (the
 * destination already took its own initial focus).
 */
@Composable
internal fun TopLevelNavigation(
    layout: NavigationLayout,
    selected: TopLevelDestination?,
    onSelect: (TopLevelDestination) -> Unit,
    modifier: Modifier = Modifier,
    focusSelectedOnStart: Boolean = false,
    contentHasFocus: () -> Boolean = { false },
) {
    val requesters = remember { TopLevelDestination.entries.associateWith { FocusRequester() } }
    if (focusSelectedOnStart && selected != null) {
        // A destination that already focused its own initial element (e.g. Home's first card) keeps it.
        LaunchedEffect(Unit) { if (!contentHasFocus()) requesters.getValue(selected).requestFocus() }
    }
    val spacing = TelvyTheme.spacing
    val item: @Composable (TopLevelDestination, Modifier) -> Unit = { destination, itemModifier ->
        NavigationItem(
            destination = destination,
            selected = destination == selected,
            onClick = { onSelect(destination) },
            modifier = itemModifier.focusRequester(requesters.getValue(destination)),
        )
    }
    val container = modifier
        .testTag(navigationTestTag(layout))
        .background(TelvyTheme.colors.surface)
        .selectableGroup()
        .dpadFocusGroup()
    when (layout) {
        NavigationLayout.BottomBar -> Row(
            modifier = container
                .dpadFocusTrap(DpadDirection.Left, DpadDirection.Right)
                .fillMaxWidth()
                .padding(spacing.s),
            horizontalArrangement = Arrangement.spacedBy(spacing.s),
        ) {
            TopLevelDestination.entries.forEach { item(it, Modifier.weight(1f)) }
        }
        NavigationLayout.NavigationRail, NavigationLayout.SideMenu -> Column(
            modifier = container
                .dpadFocusTrap(DpadDirection.Up, DpadDirection.Down)
                .fillMaxHeight()
                .width(if (layout == NavigationLayout.SideMenu) SideMenuWidth else RailWidth)
                .padding(spacing.s),
            verticalArrangement = Arrangement.spacedBy(spacing.s),
        ) {
            TopLevelDestination.entries.forEach { item(it, Modifier.fillMaxWidth()) }
        }
    }
}

@Composable
private fun NavigationItem(
    destination: TopLevelDestination,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = TelvyTheme.colors
    val shape = TelvyTheme.shapes.medium
    Box(
        modifier = modifier
            .testTag(navigationItemTestTag(destination))
            .focusHighlight(shape)
            .background(if (selected) colors.primary else Color.Transparent, shape)
            .selectable(
                selected = selected,
                role = Role.Tab,
                interactionSource = null,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = TelvyTheme.spacing.m, vertical = TelvyTheme.spacing.s),
        contentAlignment = Alignment.Center,
    ) {
        TelvyText(
            text = stringResource(destination.label),
            style = TelvyTheme.typography.labelLarge,
            color = if (selected) colors.onPrimary else colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Temporary destination content until `features-public` adds the real screens. */
@Composable
internal fun PlaceholderScreen(destination: TopLevelDestination, modifier: Modifier = Modifier) {
    TelvyMessage(text = stringResource(destination.label), modifier = modifier)
}
