package tv.telvy.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.DpadDirection
import tv.telvy.core.designsystem.focus.dpadFocusTrap
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.remote_confirm_reset
import tv.telvy.core.resources.settings_confirm_cancel
import tv.telvy.core.resources.settings_confirm_clear_crash
import tv.telvy.core.resources.settings_confirm_clear_search
import tv.telvy.core.resources.settings_confirm_import
import tv.telvy.core.resources.settings_confirm_ok
import tv.telvy.core.resources.settings_confirm_reset
import tv.telvy.core.resources.settings_confirm_reset_categories
import tv.telvy.core.resources.settings_confirm_sign_out
import kotlin.time.Duration.Companion.seconds

internal val BackKeys: Set<Key> = setOf(Key.Back, Key.Escape)
private val MessageDuration = 5.seconds

/** A modal layer over the pane: focus cannot leave it (`dpadFocusTrap`), Back closes it, pointer input stops here. */
@Composable
internal fun Overlay(onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .background(TelvyTheme.colors.surface)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .testTag(SettingsTags.OVERLAY)
            .onKeyEvent { event ->
                if (event.key !in BackKeys) return@onKeyEvent false
                if (event.type == KeyEventType.KeyUp) onBack()
                true
            }
            .dpadFocusTrap(DpadDirection.Up, DpadDirection.Down, DpadDirection.Left, DpadDirection.Right)
            .verticalScroll(rememberScrollState())
            .padding(TelvyTheme.spacing.m),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
    ) {
        content()
    }
}

@Composable
internal fun ChoiceList(choice: ChoiceRequest, controller: PaneController) {
    val initial = remember { FocusRequester() }
    SettingsSubheading(choice.title)
    choice.options.forEachIndexed { index, option ->
        val isInitial = option.selected || (index == 0 && choice.options.none { it.selected })
        SettingsActionRow(
            label = option.label,
            selected = option.selected,
            onClick = {
                option.onSelect()
                controller.closeChoice()
            },
            modifier = Modifier.testTag(
                SettingsTags.option(index)
            ).then(if (isInitial) Modifier.initialFocus(initial) else Modifier),
        )
    }
}

@Composable
internal fun ConfirmationPane(confirmation: Confirmation, viewModel: SettingsViewModel) {
    val text = when (confirmation) {
        is Confirmation.SignOut -> stringResource(Res.string.settings_confirm_sign_out)
        Confirmation.ClearSearchHistory -> stringResource(Res.string.settings_confirm_clear_search)
        Confirmation.ClearCrashLogs -> stringResource(Res.string.settings_confirm_clear_crash)
        Confirmation.ResetSettings -> stringResource(Res.string.settings_confirm_reset)
        is Confirmation.ApplyImport -> stringResource(Res.string.settings_confirm_import, confirmation.changedCount)
        Confirmation.ResetSponsorBlockCategories -> stringResource(Res.string.settings_confirm_reset_categories)
        Confirmation.ResetRemotePairing -> stringResource(Res.string.remote_confirm_reset)
    }
    val cancel = remember { FocusRequester() }
    TelvyText(
        text,
        style = TelvyTheme.typography.titleMedium,
        modifier = Modifier.testTag(SettingsTags.CONFIRMATION_TEXT)
    )
    Row(horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m)) {
        TelvyButton(
            onClick = viewModel::dismissConfirmation,
            style = TelvyButtonStyle.Secondary,
            modifier = Modifier.testTag(SettingsTags.CANCEL).initialFocus(cancel),
        ) {
            TelvyText(stringResource(Res.string.settings_confirm_cancel))
        }
        TelvyButton(onClick = viewModel::confirm, modifier = Modifier.testTag(SettingsTags.CONFIRM)) {
            TelvyText(stringResource(Res.string.settings_confirm_ok))
        }
    }
}

/** The one-shot message as a polite live region; cleared after a few seconds. */
@Composable
internal fun MessageBar(message: SettingsMessage?, viewModel: SettingsViewModel, modifier: Modifier) {
    if (message == null) return
    LaunchedEffect(message) {
        delay(MessageDuration)
        viewModel.messageShown()
    }
    Box(
        modifier
            .fillMaxWidth()
            .padding(TelvyTheme.spacing.m)
            .background(TelvyTheme.colors.surfaceVariant, TelvyTheme.shapes.medium)
            .padding(TelvyTheme.spacing.m)
            .testTag(SettingsTags.MESSAGE)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        TelvyText(stringResource(message.text))
    }
}
