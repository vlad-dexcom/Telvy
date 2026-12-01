@file:Suppress("TooManyFunctions") // The §3.2 row family shares its private building blocks.

package tv.telvy.core.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyIndication
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.focusHighlight
import tv.telvy.core.designsystem.theme.ElevationLevel
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.telvyElevation
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_collapse_state
import tv.telvy.core.resources.action_expand_state
import tv.telvy.core.resources.settings_state_off
import tv.telvy.core.resources.settings_state_on
import tv.telvy.core.ui.TelvyIcon

private val RowMinHeight = 48.dp
private val RowMinHeightTv = 56.dp
private const val ChevronExpandedDegrees = 90f

/** Minimum height of a focus target (screens-restyle §3 "Minimum targets"): 48 dp, TV 56 dp. */
@Composable
internal fun minTargetHeight(): Dp =
    if (LocalAdaptiveInfo.current.deviceType == DeviceType.Tv) RowMinHeightTv else RowMinHeight

/**
 * One focus target with the row look of §3.2: `telvyElevation(Level1, shapes.medium)`, `focusHighlight(medium)`
 * with the default scale, `TelvyIndication`, padding `spacing.m`×`spacing.s`. [interaction] adds the clickable/
 * toggleable/selectable. Disabled rows are not focusable or clickable, expose `disabled()` and use
 * `states.disabledAlpha`. [indicator] draws the navigation-style selected bar at the start edge.
 */
@Composable
private fun RowSurface(
    enabled: Boolean,
    modifier: Modifier,
    interaction: @Composable Modifier.() -> Modifier,
    indicator: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = TelvyTheme.shapes.medium
    val primary = TelvyTheme.colors.primary
    val bar = TelvyTheme.strokes.indicator
    Row(
        modifier = modifier
            .fillMaxWidth()
            .focusHighlight(shape)
            .alpha(if (enabled) 1f else TelvyTheme.states.disabledAlpha)
            .clip(shape)
            .telvyElevation(ElevationLevel.Level1, shape)
            .then(if (indicator) Modifier.startBar(bar, primary) else Modifier)
            .interaction()
            .then(if (enabled) Modifier else Modifier.semantics { disabled() })
            .defaultMinSize(minHeight = minTargetHeight())
            .padding(horizontal = TelvyTheme.spacing.m, vertical = TelvyTheme.spacing.s),
        horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

private fun Modifier.startBar(width: Dp, color: Color): Modifier = drawWithContent {
    drawContent()
    val w = width.toPx()
    val x = if (layoutDirection == LayoutDirection.Rtl) size.width - w else 0f
    drawRect(color, topLeft = Offset(x, 0f), size = Size(w, size.height))
}

@Composable
private fun rowIndication() = TelvyIndication(TelvyTheme.colors.onSurface, TelvyTheme.states)

@Composable
private fun RowScope.Texts(label: String, description: String?, labelColor: Color = TelvyTheme.colors.onSurface) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.xs)) {
        TelvyText(label, style = TelvyTheme.typography.titleMedium, color = labelColor)
        if (description != null) {
            TelvyText(description, style = TelvyTheme.typography.bodyMedium, color = TelvyTheme.colors.onSurfaceVariant)
        }
    }
}

/** One focus target, `Role.Switch`, `stateDescription` On/Off, trailing [TelvySwitch] (not separately focusable). */
@Suppress("LongParameterList") // Signature fixed by screens-restyle §3.2.
@Composable
public fun TelvyToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
) {
    val state = stringResource(if (checked) Res.string.settings_state_on else Res.string.settings_state_off)
    RowSurface(
        enabled = enabled,
        modifier = modifier,
        interaction = {
            toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = null,
                indication = if (enabled) rowIndication() else null,
                onValueChange = onCheckedChange,
            ).semantics { stateDescription = state }
        },
    ) {
        Texts(label, description)
        TelvySwitch(checked)
    }
}

/**
 * One focus target, `Role.RadioButton`, `selected` semantics, leading [TelvyRadio]. [leading] is drawn between the
 * radio and the texts (decorative, e.g. an avatar), [trailing] after them (e.g. an "Active" tag); both are
 * merged into the row's semantics (account-switcher §3.4).
 */
@Suppress(
    "LongParameterList"
) // Signature fixed by screens-restyle §3.2 plus `leading`/`trailing` (account-switcher §3.4).
@Composable
public fun TelvyRadioRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    RowSurface(
        enabled = enabled,
        modifier = modifier,
        interaction = {
            selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                interactionSource = null,
                indication = if (enabled) rowIndication() else null,
                onClick = onClick,
            )
        },
    ) {
        TelvyRadio(selected)
        leading?.invoke()
        Texts(label, description)
        trailing?.invoke()
    }
}

/** One focus target, `Role.Button`, `stateDescription` = [value]; trailing value text + chevron icon. */
@Suppress("LongParameterList") // Signature fixed by screens-restyle §3.2.
@Composable
public fun TelvyChoiceRow(
    label: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
) {
    val colors = TelvyTheme.colors
    RowSurface(
        enabled = enabled,
        modifier = modifier,
        interaction = {
            clickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = null,
                indication = if (enabled) rowIndication() else null,
                onClick = onClick,
            ).semantics { stateDescription = value }
        },
    ) {
        Texts(label, description)
        TelvyText(value, style = TelvyTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        TelvyIcon(TelvyIcon.ChevronRight, contentDescription = null, tint = colors.onSurfaceVariant)
    }
}

/**
 * One focus target, `Role.Button`. [tone] Error = destructive label colour (sign out, clear, reset). [selected] is
 * the navigation-style selection of a list item (settings section list, §3.5): a `strokes.indicator` bar in `primary`
 * at the start edge, `primary` label and `selected` semantics; never a fill.
 */
@Suppress("LongParameterList") // Signature of screens-restyle §3.2 plus `selected` (spec updated).
@Composable
public fun TelvyActionRow(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
    tone: TelvyTone = TelvyTone.Neutral,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    selected: Boolean = false,
) {
    val colors = TelvyTheme.colors
    val labelColor = when {
        tone == TelvyTone.Error -> colors.error
        selected -> colors.primary
        else -> colors.onSurface
    }
    RowSurface(
        enabled = enabled,
        modifier = modifier,
        indicator = selected,
        interaction = {
            clickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = null,
                indication = if (enabled) rowIndication() else null,
                onClick = onClick,
            ).then(if (selected) Modifier.semantics { this.selected = true } else Modifier)
        },
    ) {
        leading?.invoke()
        Texts(label, description, labelColor)
        trailing?.invoke()
    }
}

/**
 * Non-focusable description/attribution text inside a pane: `onSurfaceMuted` on panes, `onSurfaceVariant` inside a
 * [TelvySheet] or [TelvyDialog] (`surfaceActive`, where `onSurfaceMuted` is a disallowed pair).
 */
@Composable
public fun TelvyRowNote(text: String, modifier: Modifier = Modifier) {
    val colors = TelvyTheme.colors
    TelvyText(
        text,
        style = TelvyTheme.typography.bodyMedium,
        color = if (LocalOnLevel3.current) colors.onSurfaceVariant else colors.onSurfaceMuted,
        modifier = modifier.padding(horizontal = TelvyTheme.spacing.s),
    )
}

/**
 * One focus target that shows/hides a group of rows below it: `Role.Button`, `stateDescription` Expanded/Collapsed,
 * trailing chevron rotated when expanded (draw phase, snapped when `motion.reduced`). [content] is composed only
 * while expanded and indented by `spacing.l`. Collapsing while focus is inside the group moves focus to this row.
 * [modifier] applies to the row (the focus target).
 */
@Suppress("LongParameterList", "LongMethod") // Signature fixed by screens-restyle §3.2.
@Composable
public fun TelvyDisclosureRow(
    label: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = TelvyTheme.colors
    val motion = TelvyTheme.motion
    val state = stringResource(if (expanded) Res.string.action_expand_state else Res.string.action_collapse_state)
    val requester = remember { FocusRequester() }
    val focus = remember { GroupFocus() }
    val currentExpanded by rememberUpdatedState(expanded)
    val scope = rememberCoroutineScope()
    val target = if (expanded) ChevronExpandedDegrees else 0f
    val rotation = remember { Animatable(target) }
    LaunchedEffect(target, motion.reduced) {
        if (motion.reduced) {
            rotation.snapTo(target)
        } else {
            rotation.animateTo(target, tween(motion.fastMillis, easing = motion.standard))
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            // The group lost focus because its focused child was removed by collapsing: focus the row instead.
            .onFocusChanged {
                if (!it.hasFocus && focus.inside && !currentExpanded) {
                    scope.launch { runCatching { requester.requestFocus() } }
                }
                focus.group = it.hasFocus
                focus.inside = it.hasFocus && !focus.row
            },
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
    ) {
        RowSurface(
            enabled = enabled,
            modifier = modifier
                .focusRequester(requester)
                .onFocusChanged {
                    focus.row = it.isFocused
                    focus.inside = focus.group && !it.isFocused
                },
            interaction = {
                clickable(
                    enabled = enabled,
                    role = Role.Button,
                    interactionSource = null,
                    indication = if (enabled) rowIndication() else null,
                    onClick = { onExpandedChange(!expanded) },
                ).semantics { stateDescription = state }
            },
        ) {
            Texts(label, description)
            TelvyIcon(
                TelvyIcon.ChevronRight,
                contentDescription = null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier.graphicsLayer {
                    rotationZ = if (motion.reduced) target else rotation.value
                },
            )
        }
        if (expanded) {
            Column(
                Modifier.fillMaxWidth().padding(start = TelvyTheme.spacing.l),
                verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
                content = content,
            )
        }
    }
}

/** Plain focus bookkeeping of [TelvyDisclosureRow], updated by focus events (no snapshot state). */
private class GroupFocus {
    var group = false
    var row = false
    var inside = false
}
