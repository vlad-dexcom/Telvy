package tv.telvy.feature.remote.sender

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.remote_sender_button_idle
import tv.telvy.core.resources.remote_sender_forget_named
import tv.telvy.core.resources.remote_sender_notifications_denied_hint
import tv.telvy.core.resources.remote_sender_settings_forget_all
import tv.telvy.core.resources.remote_sender_settings_forget_all_desc
import tv.telvy.core.resources.remote_sender_settings_none
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.TelvyIconButton
import tv.telvy.core.ui.component.TelvyActionRow
import tv.telvy.core.ui.component.TelvyRowNote
import tv.telvy.core.ui.component.TelvyTone

/**
 * Content of the Settings "Linked TVs" section (remote-sender §3.11, phones only): the remembered TVs with Forget,
 * Connect to TV ([onConnectToTv]) and Forget all TVs ([onForgetAll] asks `Confirmation.ForgetAllTvs` first, then
 * calls [SenderSettingsViewModel.forgetAll]). [notificationsDenied] (PR-S3, §3.13): the user denied
 * `POST_NOTIFICATIONS`, so a hint explains how to turn the TV controls in notifications on.
 */
@Composable
public fun LinkedTvsSettingsContent(
    viewModel: SenderSettingsViewModel,
    onConnectToTv: () -> Unit,
    onForgetAll: () -> Unit,
    notificationsDenied: Boolean = false,
) {
    val saved by viewModel.saved.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s)) {
        if (saved.isEmpty()) {
            TelvyRowNote(
                stringResource(Res.string.remote_sender_settings_none),
                Modifier.testTag(RemoteSenderTags.LINKED_NONE)
            )
        }
        saved.forEachIndexed { index, screen ->
            TelvyActionRow(
                label = screen.name,
                onClick = onConnectToTv,
                leading = { TelvyIcon(TelvyIcon.Tv, contentDescription = null) },
                trailing = {
                    TelvyIconButton(
                        TelvyIcon.Delete,
                        stringResource(Res.string.remote_sender_forget_named, screen.name),
                        onClick = { viewModel.forget(screen.id) },
                        modifier = Modifier.testTag(RemoteSenderTags.forgetSaved(index)),
                    )
                },
                modifier = Modifier.testTag(RemoteSenderTags.saved(index)),
            )
        }
        TelvyActionRow(
            label = stringResource(Res.string.remote_sender_button_idle),
            onClick = onConnectToTv,
            leading = { TelvyIcon(TelvyIcon.Cast, contentDescription = null) },
            modifier = Modifier.testTag(RemoteSenderTags.LINKED_CONNECT),
        )
        if (notificationsDenied) {
            TelvyRowNote(
                stringResource(Res.string.remote_sender_notifications_denied_hint),
                Modifier.testTag(RemoteSenderTags.LINKED_NOTIFICATIONS_HINT),
            )
        }
        if (saved.isNotEmpty()) {
            TelvyActionRow(
                label = stringResource(Res.string.remote_sender_settings_forget_all),
                description = stringResource(Res.string.remote_sender_settings_forget_all_desc),
                onClick = onForgetAll,
                tone = TelvyTone.Error,
                modifier = Modifier.testTag(RemoteSenderTags.LINKED_FORGET_ALL),
            )
        }
    }
}
