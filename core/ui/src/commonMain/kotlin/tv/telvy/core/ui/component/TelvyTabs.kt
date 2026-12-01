package tv.telvy.core.ui.component

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import tv.telvy.core.designsystem.component.TelvyIndication
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.focusBleed
import tv.telvy.core.designsystem.focus.focusHighlight
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyTheme

/**
 * Horizontal tab row (screens-restyle §3.3): a focus group that restores the last focused tab (or the selected one
 * the first time), horizontally scrollable when it overflows. Each tab is a focus target with `Role.Tab` and
 * `selected` semantics; selection happens on Enter/click only, never on focus. Each tab: `shapes.pill`,
 * `labelLarge`, no fill. Selected = `primary` text + a `strokes.indicator` bar in `primary` under the label;
 * unselected = `onSurfaceVariant` text; focused = the v2 ring. With [focusSelectedOnStart] the selected tab gets
 * `initialFocus`. [trailing] is part of the same focus group, after the last tab.
 */
@Suppress("LongParameterList") // Signature fixed by screens-restyle §3.3.
@Composable
public fun <T> TelvyTabs(
    tabs: List<T>,
    selected: T?,
    onSelect: (T) -> Unit,
    label: @Composable (T) -> String,
    modifier: Modifier = Modifier,
    tabModifier: (T) -> Modifier = { Modifier },
    focusSelectedOnStart: Boolean = false,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val selectedRequester = remember { FocusRequester() }
    val hasSelected = selected != null && selected in tabs
    Row(
        modifier
            .focusRestorer(if (hasSelected) selectedRequester else FocusRequester.Default)
            .focusGroup()
            .focusBleed(horizontal = true)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = FocusBleed),
        horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEach { tab ->
            val isSelected = tab == selected
            val focus = when {
                !isSelected -> Modifier
                focusSelectedOnStart -> Modifier.initialFocus(selectedRequester)
                else -> Modifier.focusRequester(selectedRequester)
            }
            Tab(label(tab), isSelected, onClick = { onSelect(tab) }, modifier = tabModifier(tab).then(focus))
        }
        trailing?.invoke(this)
    }
}

@Composable
private fun Tab(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val colors = TelvyTheme.colors
    val shape = TelvyTheme.shapes.pill
    val spacing = TelvyTheme.spacing
    val bar = TelvyTheme.strokes.indicator
    Box(
        modifier
            .focusHighlight(shape)
            .clip(shape)
            .selectable(
                selected = selected,
                role = Role.Tab,
                interactionSource = null,
                indication = TelvyIndication(colors.onSurface, TelvyTheme.states),
                onClick = onClick,
            )
            .defaultMinSize(minHeight = minTargetHeight())
            .padding(horizontal = spacing.m, vertical = spacing.s),
        contentAlignment = Alignment.Center,
    ) {
        TelvyText(
            label,
            style = TelvyTheme.typography.labelLarge,
            color = if (selected) colors.primary else colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .drawWithContent {
                    drawContent()
                    if (selected) {
                        val h = bar.toPx()
                        drawRect(colors.primary, topLeft = Offset(0f, size.height - h), size = Size(size.width, h))
                    }
                }
                // The bar's room is reserved for every tab, so selecting never changes layout.
                .padding(bottom = bar + spacing.xs),
        )
    }
}
