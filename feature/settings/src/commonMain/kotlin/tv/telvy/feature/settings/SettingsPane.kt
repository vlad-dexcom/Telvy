package tv.telvy.feature.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import org.jetbrains.compose.resources.StringResource
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.remote_sender_settings_title
import tv.telvy.core.resources.remote_settings_title
import tv.telvy.core.resources.settings_msg_account_error
import tv.telvy.core.resources.settings_msg_cannot_open_folder
import tv.telvy.core.resources.settings_msg_crash_logs_cleared
import tv.telvy.core.resources.settings_msg_exported
import tv.telvy.core.resources.settings_msg_file_error
import tv.telvy.core.resources.settings_msg_file_too_large
import tv.telvy.core.resources.settings_msg_imported
import tv.telvy.core.resources.settings_msg_invalid_content
import tv.telvy.core.resources.settings_msg_language_restart
import tv.telvy.core.resources.settings_msg_newer_format
import tv.telvy.core.resources.settings_msg_no_file_picker
import tv.telvy.core.resources.settings_msg_not_a_settings_file
import tv.telvy.core.resources.settings_msg_password_too_short
import tv.telvy.core.resources.settings_msg_passwords_do_not_match
import tv.telvy.core.resources.settings_msg_search_history_cleared
import tv.telvy.core.resources.settings_msg_settings_reset
import tv.telvy.core.resources.settings_msg_wrong_password
import tv.telvy.core.resources.settings_section_about
import tv.telvy.core.resources.settings_section_accounts
import tv.telvy.core.resources.settings_section_backup
import tv.telvy.core.resources.settings_section_language
import tv.telvy.core.resources.settings_section_playback
import tv.telvy.core.resources.settings_section_privacy
import tv.telvy.core.resources.settings_section_search
import tv.telvy.core.resources.sponsorblock_action_ask
import tv.telvy.core.resources.sponsorblock_action_off
import tv.telvy.core.resources.sponsorblock_action_show
import tv.telvy.core.resources.sponsorblock_action_skip
import tv.telvy.core.resources.sponsorblock_category_filler
import tv.telvy.core.resources.sponsorblock_category_interaction
import tv.telvy.core.resources.sponsorblock_category_intro
import tv.telvy.core.resources.sponsorblock_category_music_offtopic
import tv.telvy.core.resources.sponsorblock_category_outro
import tv.telvy.core.resources.sponsorblock_category_preview
import tv.telvy.core.resources.sponsorblock_category_selfpromo
import tv.telvy.core.resources.sponsorblock_category_sponsor
import tv.telvy.player.api.SegmentAction

/** A choice list opened in place by the row [openerId] (§3.5). */
internal class ChoiceRequest(val openerId: String, val title: String, val options: List<ChoiceOption>)

internal class ChoiceOption(val label: String, val selected: Boolean, val onSelect: () -> Unit)

/** Focus bookkeeping of one pane: row requesters, the open choice list and the row to refocus when it closes. */
internal class PaneController {
    var choice by mutableStateOf<ChoiceRequest?>(null)
    var opener by mutableStateOf<String?>(null)
    var restorePending by mutableStateOf(false)
    val first = FocusRequester()
    private val requesters = mutableMapOf<String, FocusRequester>()

    fun requester(id: String): FocusRequester = requesters.getOrPut(id) { FocusRequester() }

    fun open(request: ChoiceRequest) {
        opener = request.openerId
        choice = request
    }

    fun closeChoice() {
        choice = null
        restorePending = true
    }

    /** Remembers [id] as the row that opened a confirmation. */
    fun confirmFrom(id: String) {
        opener = id
    }

    @Suppress("SwallowedException", "TooGenericExceptionCaught")
    fun restoreFocus() {
        restorePending = false
        val id = opener ?: return
        try {
            requester(id).requestFocus()
        } catch (e: IllegalStateException) {
            // The opener row is gone (e.g. the account was signed out): focus stays where the platform puts it.
        }
    }
}

/** Row modifier: test tag, focus requester for restoring focus, and the pane's first-row requester. */
internal fun Modifier.paneRow(controller: PaneController, id: String, first: Boolean = false): Modifier =
    testTag(SettingsTags.row(id))
        .then(if (first) Modifier.focusRequester(controller.first) else Modifier)
        .focusRequester(controller.requester(id))

internal val SettingsSection.title: StringResource
    get() = when (this) {
        SettingsSection.Accounts -> Res.string.settings_section_accounts
        SettingsSection.Playback -> Res.string.settings_section_playback
        SettingsSection.Search -> Res.string.settings_section_search
        SettingsSection.Privacy -> Res.string.settings_section_privacy
        SettingsSection.RemoteControl -> Res.string.remote_settings_title
        SettingsSection.LinkedTvs -> Res.string.remote_sender_settings_title
        SettingsSection.Language -> Res.string.settings_section_language
        SettingsSection.Backup -> Res.string.settings_section_backup
        SettingsSection.About -> Res.string.settings_section_about
    }

internal val SettingsMessage.text: StringResource
    get() = when (this) {
        SettingsMessage.Exported -> Res.string.settings_msg_exported
        SettingsMessage.Imported -> Res.string.settings_msg_imported
        SettingsMessage.WrongPasswordOrDamaged -> Res.string.settings_msg_wrong_password
        SettingsMessage.NotASettingsFile -> Res.string.settings_msg_not_a_settings_file
        SettingsMessage.NewerFormat -> Res.string.settings_msg_newer_format
        SettingsMessage.InvalidContent -> Res.string.settings_msg_invalid_content
        SettingsMessage.FileTooLarge -> Res.string.settings_msg_file_too_large
        SettingsMessage.FileError -> Res.string.settings_msg_file_error
        SettingsMessage.PasswordTooShort -> Res.string.settings_msg_password_too_short
        SettingsMessage.PasswordsDoNotMatch -> Res.string.settings_msg_passwords_do_not_match
        SettingsMessage.NoFilePicker -> Res.string.settings_msg_no_file_picker
        SettingsMessage.SearchHistoryCleared -> Res.string.settings_msg_search_history_cleared
        SettingsMessage.CrashLogsCleared -> Res.string.settings_msg_crash_logs_cleared
        SettingsMessage.CannotOpenFolder -> Res.string.settings_msg_cannot_open_folder
        SettingsMessage.SettingsReset -> Res.string.settings_msg_settings_reset
        SettingsMessage.AccountError -> Res.string.settings_msg_account_error
        SettingsMessage.LanguageAppliesAfterRestart -> Res.string.settings_msg_language_restart
    }

internal val SegmentCategory.label: StringResource
    get() = when (this) {
        SegmentCategory.Sponsor -> Res.string.sponsorblock_category_sponsor
        SegmentCategory.SelfPromo -> Res.string.sponsorblock_category_selfpromo
        SegmentCategory.Interaction -> Res.string.sponsorblock_category_interaction
        SegmentCategory.Intro -> Res.string.sponsorblock_category_intro
        SegmentCategory.Outro -> Res.string.sponsorblock_category_outro
        SegmentCategory.Preview -> Res.string.sponsorblock_category_preview
        SegmentCategory.MusicOfftopic -> Res.string.sponsorblock_category_music_offtopic
        SegmentCategory.Filler -> Res.string.sponsorblock_category_filler
    }

internal val SegmentAction.label: StringResource
    get() = when (this) {
        SegmentAction.Skip -> Res.string.sponsorblock_action_skip
        SegmentAction.Ask -> Res.string.sponsorblock_action_ask
        SegmentAction.Show -> Res.string.sponsorblock_action_show
        SegmentAction.Off -> Res.string.sponsorblock_action_off
    }
