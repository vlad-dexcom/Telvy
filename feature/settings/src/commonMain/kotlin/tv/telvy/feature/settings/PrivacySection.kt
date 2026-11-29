package tv.telvy.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.settings_botguard
import tv.telvy.core.resources.settings_botguard_desc
import tv.telvy.core.resources.settings_crash_clear
import tv.telvy.core.resources.settings_crash_local
import tv.telvy.core.resources.settings_crash_local_desc
import tv.telvy.core.resources.settings_crash_open_folder
import tv.telvy.core.resources.settings_crash_remote
import tv.telvy.core.resources.settings_crash_remote_desc
import tv.telvy.core.resources.settings_dearrow
import tv.telvy.core.resources.settings_dearrow_thumbnails
import tv.telvy.core.resources.settings_record_watch_history
import tv.telvy.core.resources.settings_record_watch_history_desc
import tv.telvy.core.resources.settings_ryd
import tv.telvy.core.resources.settings_sponsorblock
import tv.telvy.core.resources.settings_sponsorblock_categories
import tv.telvy.core.resources.settings_sponsorblock_reset
import tv.telvy.core.resources.settings_sponsorblock_views
import tv.telvy.core.resources.thirdparty_attribution_ryd
import tv.telvy.core.resources.thirdparty_attribution_sponsorblock
import tv.telvy.core.resources.thirdparty_dearrow_desc
import tv.telvy.core.resources.thirdparty_dearrow_thumbs_desc
import tv.telvy.core.resources.thirdparty_ryd_desc
import tv.telvy.core.resources.thirdparty_sponsorblock_desc
import tv.telvy.core.resources.thirdparty_sponsorblock_views_desc
import tv.telvy.core.settings.AppSettings
import tv.telvy.player.api.SegmentAction

@Composable
@Suppress("LongMethod") // AC-17 order: one row per privacy control.
internal fun PrivacySection(state: PrivacyUiState, viewModel: SettingsViewModel, controller: PaneController) {
    SettingsToggleRow(
        label = stringResource(Res.string.settings_sponsorblock),
        description = stringResource(Res.string.thirdparty_sponsorblock_desc),
        checked = state.sponsorBlock,
        onCheckedChange = { viewModel.set(AppSettings.SponsorBlockEnabled, it) },
        modifier = Modifier.paneRow(controller, "sponsorblock", first = true),
    )
    Column(
        Modifier.fillMaxWidth().padding(start = SubOptionIndent),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s)
    ) {
        SettingsToggleRow(
            label = stringResource(Res.string.settings_sponsorblock_views),
            description = stringResource(Res.string.thirdparty_sponsorblock_views_desc),
            checked = state.sponsorBlockSendViews,
            enabled = state.sponsorBlock,
            onCheckedChange = { viewModel.set(AppSettings.SponsorBlockSendViews, it) },
            modifier = Modifier.paneRow(controller, "sponsorblock_views"),
        )
        SettingsSubheading(stringResource(Res.string.settings_sponsorblock_categories))
        val actionLabels = SegmentAction.entries.associateWith { stringResource(it.label) }
        state.sponsorBlockCategories.toList().sortedBy { it.first.ordinal }.forEach { (category, action) ->
            val title = stringResource(category.label)
            val id = "category_${category.name}"
            SettingsChoiceRow(
                label = title,
                value = actionLabels.getValue(action),
                enabled = state.sponsorBlock,
                onClick = {
                    controller.open(
                        ChoiceRequest(
                            id,
                            title,
                            SegmentAction.entries.map { option ->
                                ChoiceOption(actionLabels.getValue(option), option == action) {
                                    viewModel.setSegmentAction(category, option)
                                }
                            }
                        ),
                    )
                },
                modifier = Modifier.paneRow(controller, id),
            )
        }
        SettingsActionRow(
            label = stringResource(Res.string.settings_sponsorblock_reset),
            enabled = state.sponsorBlock,
            onClick = {
                controller.confirmFrom("sponsorblock_reset")
                viewModel.requestResetSponsorBlockCategories()
            },
            modifier = Modifier.paneRow(controller, "sponsorblock_reset"),
        )
    }
    SettingsToggleRow(
        label = stringResource(Res.string.settings_ryd),
        description = stringResource(Res.string.thirdparty_ryd_desc),
        checked = state.returnDislike,
        onCheckedChange = { viewModel.set(AppSettings.ReturnDislikeEnabled, it) },
        modifier = Modifier.paneRow(controller, "ryd"),
    )
    SettingsToggleRow(
        label = stringResource(Res.string.settings_dearrow),
        description = stringResource(Res.string.thirdparty_dearrow_desc),
        checked = state.deArrow,
        onCheckedChange = { viewModel.set(AppSettings.DeArrowEnabled, it) },
        modifier = Modifier.paneRow(controller, "dearrow"),
    )
    SettingsToggleRow(
        label = stringResource(Res.string.settings_dearrow_thumbnails),
        description = stringResource(Res.string.thirdparty_dearrow_thumbs_desc),
        checked = state.deArrowThumbnails,
        enabled = state.deArrow,
        onCheckedChange = { viewModel.set(AppSettings.DeArrowThumbnailsEnabled, it) },
        modifier = Modifier.padding(start = SubOptionIndent).paneRow(controller, "dearrow_thumbnails"),
    )
    SettingsToggleRow(
        label = stringResource(Res.string.settings_botguard),
        description = stringResource(Res.string.settings_botguard_desc),
        checked = state.botGuard,
        onCheckedChange = { viewModel.set(AppSettings.BotGuardEnabled, it) },
        modifier = Modifier.paneRow(controller, "botguard"),
    )
    SettingsToggleRow(
        label = stringResource(Res.string.settings_record_watch_history),
        description = stringResource(Res.string.settings_record_watch_history_desc),
        checked = state.recordWatchHistory,
        onCheckedChange = { viewModel.set(AppSettings.RecordWatchHistory, it) },
        modifier = Modifier.paneRow(controller, "record_watch_history"),
    )
    CrashRows(state.crash, viewModel, controller)
    SettingsNote(
        stringResource(Res.string.thirdparty_attribution_sponsorblock),
        Modifier.testTag(SettingsTags.ATTRIBUTION)
    )
    SettingsNote(stringResource(Res.string.thirdparty_attribution_ryd), Modifier.testTag(SettingsTags.ATTRIBUTION))
}

private val SubOptionIndent = 24.dp

@Composable
private fun CrashRows(state: CrashUiState, viewModel: SettingsViewModel, controller: PaneController) {
    when (state) {
        CrashUiState.Hidden -> Unit
        is CrashUiState.RemoteOptIn -> SettingsToggleRow(
            label = stringResource(Res.string.settings_crash_remote),
            description = stringResource(Res.string.settings_crash_remote_desc),
            checked = state.enabled,
            onCheckedChange = viewModel::setCrashReporting,
            modifier = Modifier.paneRow(controller, "crash"),
        )
        is CrashUiState.LocalLogs -> {
            SettingsToggleRow(
                label = stringResource(Res.string.settings_crash_local),
                description = stringResource(Res.string.settings_crash_local_desc),
                checked = state.enabled,
                onCheckedChange = viewModel::setCrashReporting,
                modifier = Modifier.paneRow(controller, "crash"),
            )
            SettingsActionRow(
                label = stringResource(Res.string.settings_crash_open_folder),
                onClick = viewModel::openCrashLogFolder,
                modifier = Modifier.paneRow(controller, "crash_open_folder"),
            )
            SettingsActionRow(
                label = stringResource(Res.string.settings_crash_clear, state.logCount),
                onClick = {
                    controller.confirmFrom("crash_clear")
                    viewModel.requestClearCrashLogs()
                },
                modifier = Modifier.paneRow(controller, "crash_clear"),
            )
        }
    }
}
