package tv.telvy.core.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.focusBleed
import tv.telvy.core.designsystem.theme.ElevationLevel
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.telvyElevation
import kotlin.time.Duration

private val DialogMaxWidth = 560.dp
private val DialogMaxWidthTv = 640.dp

/**
 * In-composition modal layer that fills its parent (screens-restyle §3.1): `colors.scrim` over the parent and a
 * centred `telvyElevation(Level3, shapes.large)` container (max width 560 dp, TV 640 dp) with the title in
 * `titleLarge` (a heading), a vertically scrolling [body] + [notice] and the [actions] row, which stays visible.
 *
 * - D-pad focus is trapped in all four directions; pointer input never reaches the content below.
 * - Focus goes to [defaultFocus] when it appears (no implicit default) and returns there whenever the dialog loses
 *   focus (e.g. the screen below calls `requestFocus`).
 * - Every key event except the four D-pad moves is consumed after the children saw it, so no other key reaches
 *   anything outside; [LocalModalOpen] holds the dialog while composed, and only the top layer of that stack
 *   reclaims focus.
 * - Back/Escape is always consumed; before [inputGuard] has elapsed since the dialog appeared it does nothing, after
 *   it [onDismissRequest] is called on KeyUp when [dismissOnBack] (a held Back acts once).
 * - [onUserInput] is called for every key and pointer event inside it.
 * - `paneTitle = title` and `isTraversalGroup` semantics. A click on the scrim does nothing.
 * - [alwaysOnTop] (S3 addition, screens-restyle §3.1/§3.10): registers the dialog as an `alwaysOnTop` layer of
 *   [LocalModalOpen], so it stays the top layer (focus and keys) above every other dialog or sheet whenever it
 *   appeared. Only the remote pairing prompt uses it.
 */
@Suppress("LongParameterList") // Signature fixed by screens-restyle §3.1.
@Composable
public fun TelvyDialog(
    title: String,
    defaultFocus: FocusRequester,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    dismissOnBack: Boolean = true,
    inputGuard: Duration = Duration.ZERO,
    onUserInput: (() -> Unit)? = null,
    notice: (@Composable () -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit = {},
    alwaysOnTop: Boolean = false,
    actions: @Composable RowScope.() -> Unit,
) {
    val info = LocalAdaptiveInfo.current
    val spacing = TelvyTheme.spacing
    val maxWidth = if (info.deviceType == DeviceType.Tv) DialogMaxWidthTv else DialogMaxWidth
    ModalLayer(
        paneTitle = title,
        defaultFocus = defaultFocus,
        onDismissRequest = onDismissRequest,
        dismissOnBack = dismissOnBack,
        inputGuard = inputGuard,
        onUserInput = onUserInput,
        scrim = true,
        modifier = modifier.fillMaxSize(),
        alwaysOnTop = alwaysOnTop,
    ) {
        Column(
            Modifier
                .align(Alignment.Center)
                .padding(info.contentPadding)
                .padding(spacing.m)
                .widthIn(max = maxWidth)
                .telvyElevation(ElevationLevel.Level3, TelvyTheme.shapes.large)
                .padding(spacing.l),
            verticalArrangement = Arrangement.spacedBy(spacing.s),
        ) {
            TelvyText(
                title,
                style = TelvyTheme.typography.titleLarge,
                color = TelvyTheme.colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Column(
                Modifier
                    .weight(1f, fill = false)
                    .focusBleed(vertical = true)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = FocusBleed),
                verticalArrangement = Arrangement.spacedBy(spacing.m),
            ) {
                body()
                notice?.invoke()
            }
            Row(
                Modifier.align(Alignment.End),
                horizontalArrangement = Arrangement.spacedBy(spacing.m),
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
    }
}

/**
 * Button pair for dialogs: [dismissLabel] first in reading/focus order, then [confirmLabel]. Dismiss is always
 * `TelvyButton(Secondary)`. Confirm is `TelvyButton(Primary)` for Neutral/Info; for Error it is
 * `TelvyButton(Secondary)` with the label in the `error` role; for Warning a plain `TelvyButton(Secondary)` identical
 * in style to dismiss. A destructive or security-sensitive confirm is never the filled gold button.
 * [dismissEnabled] (continue-watching addition) disables the dismiss button, e.g. while the confirmed action runs.
 */
@Suppress("LongParameterList", "UnusedReceiverParameter", "ModifierParameter") // Signature fixed by §3.1.
@Composable
public fun RowScope.TelvyDialogActions(
    dismissLabel: String,
    onDismiss: () -> Unit,
    dismissModifier: Modifier,
    confirmLabel: String,
    onConfirm: () -> Unit,
    confirmModifier: Modifier,
    confirmTone: TelvyTone = TelvyTone.Neutral,
    confirmEnabled: Boolean = true,
    dismissEnabled: Boolean = true,
) {
    val label = TelvyTheme.typography.labelLarge
    TelvyButton(
        onClick = onDismiss,
        modifier = dismissModifier,
        enabled = dismissEnabled,
        style = TelvyButtonStyle.Secondary,
    ) {
        TelvyText(dismissLabel, style = label)
    }
    val primary = confirmTone == TelvyTone.Neutral || confirmTone == TelvyTone.Info
    TelvyButton(
        onClick = onConfirm,
        modifier = confirmModifier,
        enabled = confirmEnabled,
        style = if (primary) TelvyButtonStyle.Primary else TelvyButtonStyle.Secondary,
    ) {
        TelvyText(
            confirmLabel,
            style = label,
            color = if (confirmTone == TelvyTone.Error) TelvyTheme.colors.error else Color.Unspecified,
        )
    }
}
