package tv.telvy.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.app_name
import tv.telvy.core.resources.settings_about_auto_check
import tv.telvy.core.resources.settings_about_check_updates
import tv.telvy.core.resources.settings_about_dist_desktop
import tv.telvy.core.resources.settings_about_dist_foss
import tv.telvy.core.resources.settings_about_dist_full
import tv.telvy.core.resources.settings_about_license
import tv.telvy.core.resources.settings_about_licenses
import tv.telvy.core.resources.settings_about_source
import tv.telvy.core.resources.settings_about_version
import tv.telvy.core.resources.settings_accounts_active
import tv.telvy.core.resources.settings_accounts_add
import tv.telvy.core.resources.settings_accounts_google_account
import tv.telvy.core.resources.settings_accounts_guest_desc
import tv.telvy.core.resources.settings_accounts_limit_reached
import tv.telvy.core.resources.settings_accounts_reauth_desc
import tv.telvy.core.resources.settings_accounts_secure_storage_unavailable
import tv.telvy.core.resources.settings_accounts_sign_in_again
import tv.telvy.core.resources.settings_accounts_sign_out
import tv.telvy.core.resources.settings_accounts_use_guest
import tv.telvy.core.resources.settings_backup_desc
import tv.telvy.core.resources.settings_backup_export
import tv.telvy.core.resources.settings_backup_exporting
import tv.telvy.core.resources.settings_backup_import
import tv.telvy.core.resources.settings_backup_importing
import tv.telvy.core.resources.settings_backup_password
import tv.telvy.core.resources.settings_backup_password_confirm
import tv.telvy.core.resources.settings_backup_reset
import tv.telvy.core.resources.settings_language_app
import tv.telvy.core.resources.settings_language_english
import tv.telvy.core.resources.settings_language_russian
import tv.telvy.core.resources.settings_language_system
import tv.telvy.core.resources.settings_msg_language_restart
import tv.telvy.core.resources.settings_msg_no_file_picker
import tv.telvy.core.resources.settings_search_clear_history
import tv.telvy.core.resources.settings_search_history
import tv.telvy.core.resources.settings_search_history_desc
import tv.telvy.core.resources.settings_search_suggestions
import tv.telvy.core.resources.settings_search_suggestions_desc
import tv.telvy.core.resources.settings_search_tv_global
import tv.telvy.core.resources.settings_search_tv_global_desc
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.ui.SectionHeader
import tv.telvy.core.ui.TelvyImage
import tv.telvy.core.ui.component.TelvyActionRow
import tv.telvy.core.ui.component.TelvyRadio
import tv.telvy.core.ui.component.TelvyRadioRow
import tv.telvy.core.ui.component.TelvyRowNote
import tv.telvy.core.ui.component.TelvyToggleRow
import tv.telvy.core.ui.component.TelvyTone

/** The rows of [section]. The first focusable row carries [PaneController.first] (D-pad Right from the list). */
@Suppress("LongParameterList") // One optional slot per app-provided section.
@Composable
internal fun SectionContent(
    section: SettingsSection,
    state: SettingsUiState,
    viewModel: SettingsViewModel,
    controller: PaneController,
    remoteControlSection: (@Composable () -> Unit)? = null,
    linkedTvsSection: (@Composable () -> Unit)? = null,
) {
    when (section) {
        SettingsSection.Accounts -> AccountsSection(state.accounts, viewModel, controller)
        SettingsSection.Playback -> PlaybackSection(state.playback, viewModel, controller)
        SettingsSection.Search -> SearchSection(state.search, viewModel, controller)
        SettingsSection.Privacy -> PrivacySection(state.privacy, viewModel, controller)
        // The app's slot (remote-control §3.11); D-pad Right from the section list enters it via controller.first.
        SettingsSection.RemoteControl -> if (remoteControlSection != null) {
            Column(
                Modifier.focusRequester(controller.first).dpadFocusGroup(),
                verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
            ) { remoteControlSection() }
        }
        SettingsSection.LinkedTvs -> if (linkedTvsSection != null) {
            Column(
                Modifier.focusRequester(controller.first).dpadFocusGroup(),
                verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
            ) { linkedTvsSection() }
        }
        SettingsSection.Language -> LanguageSection(state.language, viewModel, controller)
        SettingsSection.Backup -> BackupSection(state.backup, viewModel, controller)
        SettingsSection.About -> AboutSection(state.about, viewModel, controller)
    }
}

@Composable
private fun AccountsSection(state: AccountsUiState, viewModel: SettingsViewModel, controller: PaneController) {
    state.accounts.forEachIndexed { index, account -> AccountItem(account, viewModel, controller, first = index == 0) }
    TelvyActionRow(
        label = stringResource(Res.string.settings_accounts_use_guest),
        description = stringResource(Res.string.settings_accounts_guest_desc),
        trailing = { TelvyRadio(state.guestActive) },
        onClick = viewModel::switchToGuest,
        modifier = Modifier
            .paneRow(controller, "guest", first = state.accounts.isEmpty())
            .activeAccount(state.guestActive),
    )
    TelvyActionRow(
        label = stringResource(Res.string.settings_accounts_add),
        enabled = state.canAddAccount,
        onClick = viewModel::addAccount,
        modifier = Modifier.paneRow(controller, "add_account"),
    )
    when {
        state.secureStorageUnavailable -> TelvyRowNote(
            stringResource(Res.string.settings_accounts_secure_storage_unavailable),
            Modifier.testTag(SettingsTags.ADD_ACCOUNT_REASON),
        )
        !state.canAddAccount -> TelvyRowNote(
            stringResource(Res.string.settings_accounts_limit_reached),
            Modifier.testTag(SettingsTags.ADD_ACCOUNT_REASON),
        )
    }
}

/** One account: the row (switch, or "Sign in again") and its "Sign out" button. */
@Composable
private fun AccountItem(account: AccountRow, viewModel: SettingsViewModel, controller: PaneController, first: Boolean) {
    val name = account.displayName ?: stringResource(Res.string.settings_accounts_google_account)
    val details = listOfNotNull(
        account.email,
        stringResource(Res.string.settings_accounts_active).takeIf { account.active },
        stringResource(Res.string.settings_accounts_reauth_desc).takeIf { account.reauthRequired },
    )
    val label = if (account.reauthRequired) stringResource(Res.string.settings_accounts_sign_in_again) else name
    val description = if (account.reauthRequired) listOfNotNull(name, account.email) else details
    Row(
        horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TelvyActionRow(
            label = label,
            description = description.joinToString(" · ").ifEmpty { null },
            trailing = { TelvyRadio(account.active) },
            onClick = {
                if (account.reauthRequired) {
                    viewModel.reauthenticate(account.id)
                } else {
                    viewModel.switchTo(account.id)
                }
            },
            leading = { Avatar(account.avatarUrl) },
            modifier = Modifier
                .weight(1f)
                .paneRow(controller, "account_${account.id}", first)
                .activeAccount(account.active),
        )
        val signOutId = "sign_out_${account.id}"
        TelvyButton(
            onClick = {
                controller.confirmFrom(signOutId)
                viewModel.requestSignOut(account.id)
            },
            style = TelvyButtonStyle.Secondary,
            modifier = Modifier.paneRow(controller, signOutId),
        ) {
            TelvyText(
                stringResource(Res.string.settings_accounts_sign_out),
                style = TelvyTheme.typography.labelLarge,
                color = TelvyTheme.colors.error,
            )
        }
    }
}

/** The active account (or guest) keeps `selected` semantics (settings AC-10); the trailing radio shows it. */
private fun Modifier.activeAccount(active: Boolean): Modifier = if (active) semantics { selected = true } else this

@Composable
private fun Avatar(url: String?) {
    val size = 40.dp
    if (url == null) return
    TelvyImage(
        thumbnails = listOf(Thumbnail(url, AvatarPixels, AvatarPixels)),
        contentDescription = null,
        modifier = Modifier.size(size),
        shape = TelvyTheme.shapes.large,
    )
}

private const val AvatarPixels = 176

@Composable
private fun SearchSection(state: SearchUiState, viewModel: SettingsViewModel, controller: PaneController) {
    TelvyToggleRow(
        label = stringResource(Res.string.settings_search_suggestions),
        description = stringResource(Res.string.settings_search_suggestions_desc),
        checked = state.suggestionsEnabled,
        onCheckedChange = { viewModel.set(AppSettings.SearchSuggestionsEnabled, it) },
        modifier = Modifier.paneRow(controller, "search_suggestions", first = true),
    )
    TelvyToggleRow(
        label = stringResource(Res.string.settings_search_history),
        description = stringResource(Res.string.settings_search_history_desc),
        checked = state.historyEnabled,
        onCheckedChange = { viewModel.set(AppSettings.SearchHistoryEnabled, it) },
        modifier = Modifier.paneRow(controller, "search_history"),
    )
    TelvyActionRow(
        label = stringResource(Res.string.settings_search_clear_history),
        tone = TelvyTone.Error,
        onClick = {
            controller.confirmFrom("clear_search_history")
            viewModel.requestClearSearchHistory()
        },
        modifier = Modifier.paneRow(controller, "clear_search_history"),
    )
    state.tvGlobalSearchEnabled?.let { enabled ->
        TelvyToggleRow(
            label = stringResource(Res.string.settings_search_tv_global),
            description = stringResource(Res.string.settings_search_tv_global_desc),
            checked = enabled,
            onCheckedChange = { viewModel.set(AppSettings.TvGlobalSearchEnabled, it) },
            modifier = Modifier.paneRow(controller, "search_tv_global"),
        )
    }
}

@Composable
private fun LanguageSection(state: LanguageUiState, viewModel: SettingsViewModel, controller: PaneController) {
    SectionHeader(stringResource(Res.string.settings_language_app))
    SettingsRegistry.UiLanguages.forEachIndexed { index, tag ->
        TelvyRadioRow(
            label = stringResource(uiLanguageLabel(tag)),
            selected = tag == state.selected,
            onClick = { viewModel.setUiLanguage(tag) },
            modifier = Modifier.paneRow(controller, "ui_language_${tag.ifEmpty { "system" }}", first = index == 0),
        )
    }
    if (state.restartRequired) TelvyRowNote(stringResource(Res.string.settings_msg_language_restart))
}

private fun uiLanguageLabel(tag: String): StringResource = when (tag) {
    "en" -> Res.string.settings_language_english
    "ru" -> Res.string.settings_language_russian
    else -> Res.string.settings_language_system
}

@Suppress("LongMethod")
@Composable
private fun BackupSection(state: BackupUiState, viewModel: SettingsViewModel, controller: PaneController) {
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    // Typed passwords never outlive the section (§3.5).
    DisposableEffect(Unit) {
        onDispose {
            password = ""
            confirmation = ""
        }
    }
    val idle = state.busy == null && state.fileAccessAvailable
    TelvyRowNote(stringResource(Res.string.settings_backup_desc))
    if (!state.fileAccessAvailable) {
        TelvyRowNote(
            stringResource(Res.string.settings_msg_no_file_picker),
            Modifier.testTag(SettingsTags.NO_FILE_PICKER)
        )
    }
    SettingsPasswordField(
        label = stringResource(Res.string.settings_backup_password),
        value = password,
        onValueChange = { password = it },
        enabled = idle,
        modifier = Modifier.paneRow(controller, "password", first = idle),
    )
    SettingsPasswordField(
        label = stringResource(Res.string.settings_backup_password_confirm),
        value = confirmation,
        onValueChange = { confirmation = it },
        enabled = idle,
        modifier = Modifier.paneRow(controller, "password_confirm"),
    )
    TelvyActionRow(
        label = stringResource(Res.string.settings_backup_export),
        enabled = idle,
        onClick = {
            val first = password.toCharArray()
            val second = confirmation.toCharArray()
            password = ""
            confirmation = ""
            viewModel.export(first, second)
        },
        modifier = Modifier.paneRow(controller, "export"),
    )
    TelvyActionRow(
        label = stringResource(Res.string.settings_backup_import),
        enabled = idle,
        onClick = {
            val first = password.toCharArray()
            password = ""
            confirmation = ""
            controller.confirmFrom("import")
            viewModel.import(first)
        },
        modifier = Modifier.paneRow(controller, "import"),
    )
    TelvyActionRow(
        label = stringResource(Res.string.settings_backup_reset),
        tone = TelvyTone.Error,
        enabled = state.busy == null,
        onClick = {
            controller.confirmFrom("reset")
            viewModel.requestResetSettings()
        },
        modifier = Modifier.paneRow(controller, "reset", first = !idle),
    )
    when (state.busy) {
        BackupOperation.Exporting -> TelvyRowNote(stringResource(Res.string.settings_backup_exporting))
        BackupOperation.Importing -> TelvyRowNote(stringResource(Res.string.settings_backup_importing))
        null -> Unit
    }
}

@Composable
private fun AboutSection(state: AboutUiState, viewModel: SettingsViewModel, controller: PaneController) {
    SectionHeader(stringResource(Res.string.app_name))
    val distribution = stringResource(
        when (state.distribution) {
            SettingsDistribution.AndroidFull -> Res.string.settings_about_dist_full
            SettingsDistribution.AndroidFoss -> Res.string.settings_about_dist_foss
            SettingsDistribution.Desktop -> Res.string.settings_about_dist_desktop
        },
    )
    TelvyRowNote(
        stringResource(Res.string.settings_about_version, state.versionName) + " · " + distribution,
        Modifier.testTag(SettingsTags.VERSION)
    )
    TelvyRowNote(stringResource(Res.string.settings_about_license))
    TelvyRowNote(stringResource(Res.string.settings_about_source))
    if (state.updatesSupported) {
        TelvyActionRow(
            label = stringResource(Res.string.settings_about_check_updates),
            onClick = viewModel::checkForUpdates,
            modifier = Modifier.paneRow(controller, "check_updates", first = true),
        )
        TelvyToggleRow(
            label = stringResource(Res.string.settings_about_auto_check),
            checked = state.autoCheck,
            onCheckedChange = { viewModel.set(AppSettings.UpdateAutoCheck, it) },
            modifier = Modifier.paneRow(controller, "auto_check"),
        )
    }
    TelvyActionRow(
        label = stringResource(Res.string.settings_about_licenses),
        onClick = viewModel::openLicenses,
        modifier = Modifier.paneRow(controller, "licenses", first = !state.updatesSupported),
    )
}
