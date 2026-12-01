package tv.telvy.feature.remote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.remote_discovery_error
import tv.telvy.core.resources.remote_discovery_no_lan
import tv.telvy.core.resources.remote_discovery_visible
import tv.telvy.core.resources.remote_settings_approved
import tv.telvy.core.resources.remote_settings_connected
import tv.telvy.core.resources.remote_settings_device_waiting
import tv.telvy.core.resources.remote_settings_discovery
import tv.telvy.core.resources.remote_settings_discovery_desc
import tv.telvy.core.resources.remote_settings_enable
import tv.telvy.core.resources.remote_settings_enable_desc
import tv.telvy.core.resources.remote_settings_forget
import tv.telvy.core.resources.remote_settings_link_code
import tv.telvy.core.resources.remote_settings_none_approved
import tv.telvy.core.resources.remote_settings_none_connected
import tv.telvy.core.resources.remote_settings_reset
import tv.telvy.core.resources.remote_settings_reset_desc
import tv.telvy.core.resources.remote_settings_status
import tv.telvy.core.resources.remote_settings_status_discovery
import tv.telvy.core.resources.remote_settings_storage_unavailable
import tv.telvy.core.resources.remote_settings_tainted
import tv.telvy.core.resources.remote_status_connected
import tv.telvy.core.resources.remote_status_connecting
import tv.telvy.core.resources.remote_status_offline
import tv.telvy.core.resources.remote_status_paused
import tv.telvy.core.resources.remote_status_reconnecting
import tv.telvy.core.resources.remote_status_starting
import tv.telvy.core.resources.remote_unknown_device
import tv.telvy.core.ui.SectionHeader
import tv.telvy.core.ui.component.TelvyActionRow
import tv.telvy.core.ui.component.TelvyNotice
import tv.telvy.core.ui.component.TelvyRowNote
import tv.telvy.core.ui.component.TelvyToggleRow
import tv.telvy.core.ui.component.TelvyTone
import tv.telvy.data.remote.api.DiscoveryStatus
import tv.telvy.data.remote.api.LoungeStatus
import tv.telvy.data.remote.api.RemoteControlState
import tv.telvy.data.remote.api.RemoteDevice

/**
 * Content of the Settings "Remote control" section (§3.11), placed by :app:shared into `SettingsScreen`'s slot:
 * master toggle; when on, the status line, "Show on my Wi-Fi network" (hidden on Windows), the "unrecognized
 * device" warning, "Link with TV code", connected and approved devices (with Forget) and "Reset pairing". Rows are
 * the `:core:ui` §3.2 components (screens-restyle §3.10); the warning is a `TelvyNotice(Warning)`.
 */
@Composable
public fun RemoteControlSettingsContent(state: RemoteSettingsUiState, actions: RemoteSettingsActions) {
    Column(verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s)) {
        TelvyToggleRow(
            label = stringResource(Res.string.remote_settings_enable),
            description = stringResource(Res.string.remote_settings_enable_desc),
            checked = state.enabled,
            enabled = state.enabled || !state.secureStorageUnavailable,
            onCheckedChange = actions::setEnabled,
            modifier = Modifier.testTag(RemoteTags.SETTINGS_TOGGLE),
        )
        if (state.secureStorageUnavailable) {
            TelvyRowNote(
                stringResource(Res.string.remote_settings_storage_unavailable),
                Modifier.testTag(RemoteTags.STORAGE),
            )
        }
        if (state.enabled && !state.secureStorageUnavailable) EnabledContent(state, actions)
    }
}

@Composable
private fun EnabledContent(state: RemoteSettingsUiState, actions: RemoteSettingsActions) {
    val running = state.control as? RemoteControlState.Running
    TelvyRowNote(statusText(state.control), Modifier.testTag(RemoteTags.STATUS))
    if (state.discoverySupported) {
        TelvyToggleRow(
            label = stringResource(Res.string.remote_settings_discovery),
            description = stringResource(Res.string.remote_settings_discovery_desc),
            checked = state.discoveryEnabled,
            onCheckedChange = actions::setDiscoveryEnabled,
            modifier = Modifier.testTag(RemoteTags.SETTINGS_DISCOVERY),
        )
    }
    if (running?.tainted == true) {
        TelvyNotice(
            stringResource(Res.string.remote_settings_tainted),
            Modifier.fillMaxWidth().testTag(RemoteTags.TAINTED),
            tone = TelvyTone.Warning,
        )
    }
    TelvyActionRow(
        label = stringResource(Res.string.remote_settings_link_code),
        onClick = actions::openLinkCode,
        modifier = Modifier.testTag(RemoteTags.SETTINGS_LINK_CODE),
    )
    SectionHeader(stringResource(Res.string.remote_settings_connected))
    val connected = running?.connected.orEmpty()
    if (connected.isEmpty()) TelvyRowNote(stringResource(Res.string.remote_settings_none_connected))
    connected.forEach { device ->
        val waiting = device.id in state.pending
        val name = device.displayName()
        val text = if (waiting) stringResource(Res.string.remote_settings_device_waiting, name) else name
        TelvyRowNote(text, Modifier.testTag(RemoteTags.connected(device.id.value)))
    }
    SectionHeader(stringResource(Res.string.remote_settings_approved))
    val approved = running?.approved.orEmpty()
    if (approved.isEmpty()) TelvyRowNote(stringResource(Res.string.remote_settings_none_approved))
    approved.forEach { device ->
        TelvyActionRow(
            label = stringResource(Res.string.remote_settings_forget, device.displayName()),
            tone = TelvyTone.Error,
            onClick = { actions.forget(device.id) },
            modifier = Modifier.testTag(RemoteTags.forget(device.id.value)),
        )
    }
    TelvyActionRow(
        label = stringResource(Res.string.remote_settings_reset),
        description = stringResource(Res.string.remote_settings_reset_desc),
        tone = TelvyTone.Error,
        onClick = actions::resetPairing,
        modifier = Modifier.testTag(RemoteTags.SETTINGS_RESET),
    )
}

@Composable
private fun statusText(control: RemoteControlState): String {
    val lounge = stringResource(loungeText(control))
    val discovery = (control as? RemoteControlState.Running)?.discovery?.let(::discoveryText)
    return if (discovery == null) {
        stringResource(Res.string.remote_settings_status, lounge)
    } else {
        stringResource(Res.string.remote_settings_status_discovery, lounge, stringResource(discovery))
    }
}

private fun loungeText(control: RemoteControlState): StringResource = when (control) {
    is RemoteControlState.Running -> when (control.lounge) {
        LoungeStatus.Connecting -> Res.string.remote_status_connecting
        LoungeStatus.Connected -> Res.string.remote_status_connected
        LoungeStatus.Reconnecting -> Res.string.remote_status_reconnecting
        LoungeStatus.Offline -> Res.string.remote_status_offline
    }
    RemoteControlState.Paused -> Res.string.remote_status_paused
    RemoteControlState.Starting -> Res.string.remote_status_starting
    RemoteControlState.Disabled, is RemoteControlState.Unavailable -> Res.string.remote_status_offline
}

private fun discoveryText(status: DiscoveryStatus): StringResource? = when (status) {
    DiscoveryStatus.Advertising -> Res.string.remote_discovery_visible
    DiscoveryStatus.NoLanInterface -> Res.string.remote_discovery_no_lan
    DiscoveryStatus.Error -> Res.string.remote_discovery_error
    DiscoveryStatus.Off, DiscoveryStatus.UnsupportedPlatform -> null
}

/** The V9-sanitized name, or the localized "Unknown device" when it is empty. */
@Composable
internal fun RemoteDevice.displayName(): String =
    name.ifEmpty { stringResource(Res.string.remote_unknown_device) }
