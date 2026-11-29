package tv.telvy.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.insertTextAtCursor
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.requestFocus
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setText
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.focusHighlight
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.settings_state_off
import tv.telvy.core.resources.settings_state_on

private const val DisabledAlpha = 0.38f

/**
 * One focus target: surface, focus ring ([focusHighlight]), label and optional description. Disabled rows are not
 * focusable or clickable and expose `disabled()` (AC-52).
 */
@Suppress("LongParameterList") // Private building block of the rows below.
@Composable
private fun RowSurface(
    enabled: Boolean,
    selected: Boolean,
    interaction: Modifier.() -> Modifier,
    modifier: Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = TelvyTheme.colors
    val shape = TelvyTheme.shapes.medium
    Row(
        modifier = modifier
            .fillMaxWidth()
            .focusHighlight(shape, focusedScale = 1.02f)
            .alpha(if (enabled) 1f else DisabledAlpha)
            .clip(shape)
            .background(if (selected) colors.primary else colors.surfaceVariant, shape)
            .interaction()
            .then(if (enabled) Modifier else Modifier.semantics { disabled() })
            .defaultMinSize(minHeight = 48.dp)
            .padding(horizontal = TelvyTheme.spacing.m, vertical = TelvyTheme.spacing.s),
        horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun RowScope.Texts(label: String, description: String?, selected: Boolean = false) {
    val colors = TelvyTheme.colors
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.xs)) {
        TelvyText(
            label,
            style = TelvyTheme.typography.bodyLarge,
            color = if (selected) colors.onPrimary else colors.onSurface,
        )
        if (description != null) {
            TelvyText(
                description,
                style = TelvyTheme.typography.bodyMedium,
                color = if (selected) colors.onPrimary else colors.onSurfaceVariant,
            )
        }
    }
}

/** On/off row: `Role.Switch`, state description "On"/"Off" (AC-48). */
@Suppress("LongParameterList")
@Composable
internal fun SettingsToggleRow(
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
        selected = false,
        interaction = {
            toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = null,
                indication = null,
                onValueChange = onCheckedChange,
            ).semantics { stateDescription = state }
        },
        modifier = modifier,
    ) {
        Texts(label, description)
        SwitchIndicator(checked)
    }
}

@Composable
private fun SwitchIndicator(checked: Boolean) {
    val colors = TelvyTheme.colors
    val shape = TelvyTheme.shapes.large
    Box(
        Modifier
            .clip(shape)
            .background(if (checked) colors.primary else colors.surface, shape)
            .border(1.dp, colors.onSurfaceVariant, shape)
            .padding(horizontal = TelvyTheme.spacing.s, vertical = TelvyTheme.spacing.xs),
    ) {
        TelvyText(
            stringResource(if (checked) Res.string.settings_state_on else Res.string.settings_state_off),
            style = TelvyTheme.typography.labelLarge,
            color = if (checked) colors.onPrimary else colors.onSurface,
        )
    }
}

/** A row that shows its current [value] and opens an in-place choice list: `Role.Button`, state = the value. */
@Suppress("LongParameterList")
@Composable
internal fun SettingsChoiceRow(
    label: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
) {
    RowSurface(
        enabled = enabled,
        selected = false,
        interaction = {
            clickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = null,
                indication = null,
                onClick = onClick
            )
                .semantics { stateDescription = value }
        },
        modifier = modifier,
    ) {
        Texts(label, description)
        TelvyText(value, style = TelvyTheme.typography.labelLarge, color = TelvyTheme.colors.onSurfaceVariant)
    }
}

/** A button row; [selected] marks the current option of a choice list (state description "Selected"). */
@Suppress("LongParameterList")
@Composable
internal fun SettingsActionRow(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
    selected: Boolean? = null,
    leading: (@Composable () -> Unit)? = null,
) {
    RowSurface(
        enabled = enabled,
        selected = selected == true,
        interaction = {
            clickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = null,
                indication = null,
                onClick = onClick
            )
                .then(if (selected != null) Modifier.semantics { this.selected = selected } else Modifier)
        },
        modifier = modifier,
    ) {
        leading?.invoke()
        Texts(label, description, selected = selected == true)
    }
}

/** Non-focusable text inside a pane (descriptions, attributions, reasons). */
@Composable
internal fun SettingsNote(text: String, modifier: Modifier = Modifier) {
    TelvyText(
        text,
        style = TelvyTheme.typography.bodyMedium,
        color = TelvyTheme.colors.onSurfaceVariant,
        modifier = modifier.padding(horizontal = TelvyTheme.spacing.s),
    )
}

@Composable
internal fun SettingsSubheading(text: String, modifier: Modifier = Modifier) {
    TelvyText(
        text,
        style = TelvyTheme.typography.titleMedium,
        modifier = modifier.padding(top = TelvyTheme.spacing.s, start = TelvyTheme.spacing.s),
    )
}

/**
 * Masked password field: never shows the typed text, no autofill or suggestions (`KeyboardType.Password`,
 * autocorrect off), and accessibility gets only the [label] (AC-48).
 */
@Composable
internal fun SettingsPasswordField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = TelvyTheme.colors
    val shape = TelvyTheme.shapes.medium
    var focused by remember { mutableStateOf(false) }
    val requester = remember { FocusRequester() }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.xs)) {
        TelvyText(label, style = TelvyTheme.typography.labelLarge, modifier = Modifier.clearAndSetSemantics { })
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            textStyle = TelvyTheme.typography.bodyLarge.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(requester)
                .onFocusChanged { focused = it.isFocused }
                .border(if (focused) 2.dp else 1.dp, if (focused) colors.primary else colors.onSurfaceVariant, shape)
                .padding(horizontal = TelvyTheme.spacing.m, vertical = TelvyTheme.spacing.s)
                // Only the label is exposed: no text, no masked text (AC-48).
                .clearAndSetSemantics {
                    contentDescription = label
                    password()
                    if (enabled) {
                        requestFocus { requester.requestFocus() }
                        setText { text ->
                            onValueChange(text.text)
                            true
                        }
                        insertTextAtCursor { text ->
                            onValueChange(value + text.text)
                            true
                        }
                    } else {
                        disabled()
                    }
                },
        )
    }
}
