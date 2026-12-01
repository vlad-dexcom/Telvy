package tv.telvy.app

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyIndication
import tv.telvy.core.designsystem.focus.focusHighlight
import tv.telvy.core.designsystem.input.InputMode
import tv.telvy.core.designsystem.input.LocalInputMode
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.ui.TelvyIcon

/** Touch target of a bottom-bar item and minimum item height elsewhere (AC-3); the bar's other 8dp is its inset. */
internal val BottomBarItemHeight = 48.dp
private val IconSize = 24.dp

/** 24dp × the TV scale 1.25, on the 4dp grid (§7 decision 9). */
private val TvDrawerIconSize = 32.dp

/** The bottom-bar indicator spans the icon plate: the icon plus `spacing.m` on each side. */
private val IconPlateWidth = 56.dp

internal enum class ItemStyle { BottomBar, Rail, SideMenu, Drawer }

@Suppress("LongParameterList") // The item's state, its anatomy and the drawer's label reveal.
@Composable
internal fun NavigationItem(
    destination: TopLevelDestination,
    selected: Boolean,
    onClick: () -> Unit,
    style: ItemStyle,
    labelAlpha: () -> Float,
    modifier: Modifier = Modifier,
) {
    val colors = TelvyTheme.colors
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
        ItemContent(
            style = style,
            icon = if (selected) destination.selectedIcon else destination.icon,
            label = stringResource(destination.label),
            contentColor = contentColor,
            labelAlpha = labelAlpha,
        )
        if (selected) SelectedIndicator(destination, topEdge = style == ItemStyle.BottomBar)
    }
}

/** Icon over label (bar, rail) or icon + label in a row (side menu, drawer), per §3.3. */
@Composable
private fun BoxScope.ItemContent(
    style: ItemStyle,
    icon: TelvyIcon,
    label: String,
    contentColor: () -> Color,
    labelAlpha: () -> Float,
) {
    val spacing = TelvyTheme.spacing
    val stacked = style == ItemStyle.BottomBar || style == ItemStyle.Rail
    val labelStyle = if (stacked) TelvyTheme.typography.labelMedium else TelvyTheme.typography.labelLarge
    val iconSize = if (style == ItemStyle.Drawer) TvDrawerIconSize else IconSize
    if (stacked) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = spacing.xs, vertical = if (style == ItemStyle.Rail) spacing.s else 0.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            NavigationIcon(icon, iconSize, contentColor)
            NavigationLabel(label, labelStyle, contentColor)
        }
    } else {
        val drawer = style == ItemStyle.Drawer
        Row(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .fillMaxWidth()
                // Drawer: the 32dp icon is centred in the collapsed 56dp item; the label then gets no width.
                .padding(horizontal = if (drawer) spacing.s + spacing.xs else spacing.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NavigationIcon(icon, iconSize, contentColor)
            Spacer(Modifier.width(spacing.m))
            NavigationLabel(
                label,
                labelStyle,
                contentColor,
                Modifier.weight(1f).then(if (drawer) Modifier.graphicsLayer { alpha = labelAlpha() } else Modifier),
            )
        }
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
