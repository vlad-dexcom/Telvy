package tv.telvy.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyIndication
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.focusHighlight
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_show_all

private val PhoneTouchTarget = 48.dp

/**
 * Row/section title in `typography.titleLarge`, 1 line + ellipsis, and, when [onShowAll] is set and the device type
 * is not Tv, a trailing "All" action: localized `action_show_all` in `labelLarge`, `primary`, followed by
 * `TelvyIcon.ChevronRight`; `Role.Button`, `focusHighlight(shapes.pill)`, `TelvyIndication`. The title is a
 * semantics heading. The height is fixed per device type with or without "All" (cards-and-rows-restyle §3.3 R4);
 * on TV the header has no focusable element (R2: "All" is a trailing tile of the row instead).
 */
@Composable
public fun SectionHeader(title: String, modifier: Modifier = Modifier, onShowAll: (() -> Unit)? = null) {
    val action = onShowAll?.takeIf { LocalAdaptiveInfo.current.deviceType != DeviceType.Tv }
    Row(
        modifier = modifier.fillMaxWidth().height(sectionHeaderHeight()),
        horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TelvyText(
            text = title,
            style = TelvyTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (action != null) ShowAllAction(action)
    }
}

/** One `titleLarge` line + `spacing.s` top and bottom, and at least the "All" action height (R4). */
@Composable
internal fun sectionHeaderHeight(): Dp {
    val typography = TelvyTheme.typography
    val spacing = TelvyTheme.spacing
    return with(LocalDensity.current) {
        max(
            typography.titleLarge.lineHeight.toPx().toDp() + spacing.s * 2,
            typography.labelLarge.lineHeight.toPx().toDp() + spacing.xs * 2,
        )
    }
}

/**
 * TV only (cards-and-rows-restyle R4a, designsystem-v2 §3.7.1): the space between the bottom of the header's title
 * line and the cards below is [HeaderCardGap], clearly smaller than the gap between rows ([contentGroupGap]), so the
 * header reads as part of its row (proximity). A focused card's glow may slightly overlap the title. The header keeps
 * its fixed R4 height; this is the extra space below it (0 on phone/desktop, R4 unchanged there).
 */
@Composable
internal fun sectionHeaderGlowGap(): Dp =
    if (LocalAdaptiveInfo.current.deviceType == DeviceType.Tv) HeaderCardGap - TelvyTheme.spacing.s else 0.dp

/** Title line-box bottom to card top on TV (R4a). */
internal val HeaderCardGap = 16.dp

@Composable
private fun ShowAllAction(onClick: () -> Unit) {
    val colors = TelvyTheme.colors
    val shape = TelvyTheme.shapes.pill
    val label = TelvyTheme.typography.labelLarge
    Row(
        modifier = Modifier
            .focusHighlight(shape)
            .clip(shape)
            .clickable(
                role = Role.Button,
                interactionSource = null,
                indication = TelvyIndication(colors.primary, TelvyTheme.states),
                onClick = onClick,
            )
            .padding(horizontal = TelvyTheme.spacing.s, vertical = TelvyTheme.spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TelvyText(stringResource(Res.string.action_show_all), style = label, color = colors.primary, maxLines = 1)
        TelvyIcon(
            TelvyIcon.ChevronRight,
            contentDescription = null,
            size = with(LocalDensity.current) { label.lineHeight.toPx().toDp() },
            tint = colors.primary,
        )
    }
}

/**
 * Round icon-only button (cards-and-rows-restyle §3.6): visual circle 40dp (Phone/Desktop) / 48dp (TV); on Phone the
 * layout bounds are at least 48dp (touch target) with the circle centred. Fill `surface`, icon tint
 * `onSurfaceVariant` (24dp; 28dp TV); `focusHighlight(CircleShape)`, `TelvyIndication`, `Role.Button`,
 * [contentDescription] required. Disabled: not focusable, `states.disabledAlpha`.
 */
@Composable
public fun TelvyIconButton(
    icon: TelvyIcon,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val deviceType = LocalAdaptiveInfo.current.deviceType
    val tv = deviceType == DeviceType.Tv
    val colors = TelvyTheme.colors
    val circle = if (tv) 48.dp else 40.dp
    val minBounds = if (deviceType == DeviceType.Phone) PhoneTouchTarget else 0.dp
    Box(
        modifier = modifier
            // Outermost merging semantics: the node reports the touch-target bounds, not just the circle.
            .semantics(mergeDescendants = true) { this.contentDescription = contentDescription }
            .minBounds(minBounds)
            .size(circle)
            .focusHighlight(CircleShape)
            .alpha(if (enabled) 1f else TelvyTheme.states.disabledAlpha)
            .clip(CircleShape)
            .background(colors.surface, CircleShape)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = null,
                indication = if (enabled) TelvyIndication(colors.onSurfaceVariant, TelvyTheme.states) else null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        TelvyIcon(icon, contentDescription = null, size = if (tv) 28.dp else 24.dp, tint = colors.onSurfaceVariant)
    }
}

/**
 * Layout bounds of at least [min] with the rest of the chain centred inside; the touch target of the smaller
 * clickable is extended to the bounds by Compose's minimum touch target rule.
 */
private fun Modifier.minBounds(min: Dp): Modifier = if (min == 0.dp) {
    this
} else {
    layout { measurable, constraints ->
        val minPx = min.roundToPx()
        val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
        val width = maxOf(placeable.width, minPx).coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = maxOf(placeable.height, minPx).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) { placeable.place((width - placeable.width) / 2, (height - placeable.height) / 2) }
    }
}
