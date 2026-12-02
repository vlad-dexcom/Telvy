package tv.telvy.feature.settings

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.remote_confirm_reset
import tv.telvy.core.resources.remote_sender_confirm_forget_all
import tv.telvy.core.resources.settings_confirm_cancel
import tv.telvy.core.resources.settings_confirm_clear_crash
import tv.telvy.core.resources.settings_confirm_clear_search
import tv.telvy.core.resources.settings_confirm_import
import tv.telvy.core.resources.settings_confirm_ok
import tv.telvy.core.resources.settings_confirm_reset
import tv.telvy.core.resources.settings_confirm_reset_categories
import tv.telvy.core.resources.settings_confirm_sign_out
import tv.telvy.core.ui.component.TelvyDialog
import tv.telvy.core.ui.component.TelvyDialogActions
import tv.telvy.core.ui.component.TelvyNotice
import tv.telvy.core.ui.component.TelvyRadioRow
import tv.telvy.core.ui.component.TelvySheet
import tv.telvy.core.ui.component.TelvyTone
import kotlin.time.Duration.Companion.seconds

internal val BackKeys: Set<Key> = setOf(Key.Back, Key.Escape)
private val MessageDuration = 5.seconds

/**
 * A choice list as a [TelvySheet] over the pane (screens-restyle §3.5): radio rows, initial focus on the selected
 * option (or the first); focus cannot leave it; Back closes it. The pane reaches the screen edges, so the sheet
 * keeps the default safe-area insets (designsystem-v2 §3.5a).
 */
@Composable
internal fun BoxScope.ChoiceSheet(choice: ChoiceRequest, controller: PaneController) {
    val initial = remember(choice) { FocusRequester() }
    TelvySheet(
        title = choice.title,
        defaultFocus = initial,
        onDismissRequest = controller::closeChoice,
        modifier = Modifier.testTag(SettingsTags.OVERLAY),
    ) {
        choice.options.forEachIndexed { index, option ->
            val isInitial = option.selected || (index == 0 && choice.options.none { it.selected })
            TelvyRadioRow(
                label = option.label,
                selected = option.selected,
                onClick = {
                    option.onSelect()
                    controller.closeChoice()
                },
                modifier = Modifier
                    .testTag(SettingsTags.option(index))
                    .then(if (isInitial) Modifier.focusRequester(initial) else Modifier),
            )
        }
    }
}

/** Confirm-tone of a confirmation: every destructive one renders its confirm label in `error` (§3.5). */
private val Confirmation.tone: TelvyTone
    get() = if (this is Confirmation.ApplyImport) TelvyTone.Neutral else TelvyTone.Error

/** A [Confirmation] as a [TelvyDialog]: Cancel has the default focus; only Confirm calls `confirm()`. */
@Composable
internal fun ConfirmationDialog(confirmation: Confirmation, viewModel: SettingsViewModel) {
    val text = when (confirmation) {
        is Confirmation.SignOut -> stringResource(Res.string.settings_confirm_sign_out)
        Confirmation.ClearSearchHistory -> stringResource(Res.string.settings_confirm_clear_search)
        Confirmation.ClearCrashLogs -> stringResource(Res.string.settings_confirm_clear_crash)
        Confirmation.ResetSettings -> stringResource(Res.string.settings_confirm_reset)
        is Confirmation.ApplyImport -> stringResource(Res.string.settings_confirm_import, confirmation.changedCount)
        Confirmation.ResetSponsorBlockCategories -> stringResource(Res.string.settings_confirm_reset_categories)
        Confirmation.ResetRemotePairing -> stringResource(Res.string.remote_confirm_reset)
        Confirmation.ForgetAllTvs -> stringResource(Res.string.remote_sender_confirm_forget_all)
    }
    val cancel = remember { FocusRequester() }
    TelvyDialog(
        title = text,
        defaultFocus = cancel,
        onDismissRequest = viewModel::dismissConfirmation,
        modifier = Modifier.testTag(SettingsTags.OVERLAY),
    ) {
        TelvyDialogActions(
            dismissLabel = stringResource(Res.string.settings_confirm_cancel),
            onDismiss = viewModel::dismissConfirmation,
            dismissModifier = Modifier.testTag(SettingsTags.CANCEL).focusRequester(cancel),
            confirmLabel = stringResource(Res.string.settings_confirm_ok),
            onConfirm = viewModel::confirm,
            confirmModifier = Modifier.testTag(SettingsTags.CONFIRM),
            confirmTone = confirmation.tone,
        )
    }
}

/** Failures show the Error tone, everything else Info. */
private val SettingsMessage.tone: TelvyTone
    get() = when (this) {
        SettingsMessage.Exported, SettingsMessage.Imported, SettingsMessage.SearchHistoryCleared,
        SettingsMessage.CrashLogsCleared, SettingsMessage.SettingsReset, SettingsMessage.LanguageAppliesAfterRestart,
        -> TelvyTone.Info
        else -> TelvyTone.Error
    }

/** The one-shot message as a polite live-region [TelvyNotice]; cleared after 5 s. */
@Composable
internal fun MessageBar(message: SettingsMessage?, viewModel: SettingsViewModel, modifier: Modifier) {
    if (message == null) return
    LaunchedEffect(message) {
        delay(MessageDuration)
        viewModel.messageShown()
    }
    TelvyNotice(
        text = stringResource(message.text),
        modifier = modifier.fillMaxWidth().padding(TelvyTheme.spacing.m).testTag(SettingsTags.MESSAGE),
        tone = message.tone,
        liveRegion = true,
    )
}
