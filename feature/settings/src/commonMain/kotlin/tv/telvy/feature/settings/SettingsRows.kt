package tv.telvy.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.insertTextAtCursor
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.requestFocus
import androidx.compose.ui.semantics.setText
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.TelvyTheme

private val MinTarget = 48.dp
private val MinTargetTv = 56.dp

/**
 * Masked password field: never shows the typed text, no autofill or suggestions (`KeyboardType.Password`,
 * autocorrect off), and accessibility gets only the [label] (AC-48). The settings rows themselves are the
 * `:core:ui` §3.2 components (screens-restyle).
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
    val tv = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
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
                // screens-restyle §3.5: `surfaceLow` fill, `outline` hairline, `focusRing` border when focused.
                .background(colors.surfaceLow, shape)
                .border(
                    if (focused) TelvyTheme.strokes.focusRing else TelvyTheme.strokes.hairline,
                    if (focused) colors.focusRing else colors.outline,
                    shape,
                )
                .defaultMinSize(minHeight = if (tv) MinTargetTv else MinTarget)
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
