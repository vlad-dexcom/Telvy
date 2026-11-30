@file:Suppress("TooManyFunctions") // Small private row building blocks of one section.

package tv.telvy.feature.remote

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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.focusHighlight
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
import tv.telvy.core.resources.settings_state_off
import tv.telvy.core.resources.settings_state_on
import tv.telvy.data.remote.api.DiscoveryStatus
import tv.telvy.data.remote.api.LoungeStatus
import tv.telvy.data.remote.api.RemoteControlState
import tv.telvy.data.remote.api.RemoteDevice

private const val DisabledAlpha = 0.38f

/**
 * Content of the Settings "Remote control" section (§3.11), placed by :app:shared into `SettingsScreen`'s slot:
 * master toggle; when on, the status line, "Show on my Wi-Fi network" (hidden on Windows), the "unrecognized
 * device" warning, "Link with TV code", connected and approved devices (with Forget) and "Reset pairing".
 */
@Composable
public fun RemoteControlSettingsContent(state: RemoteSettingsUiState, actions: RemoteSettingsActions) {
    Column(verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s)) {
        ToggleRow(
            label = stringResource(Res.string.remote_settings_enable),
            description = stringResource(Res.string.remote_settings_enable_desc),
            checked = state.enabled,
            enabled = state.enabled || !state.secureStorageUnavailable,
            onCheckedChange = actions::setEnabled,
            modifier = Modifier.testTag(RemoteTags.SETTINGS_TOGGLE),
        )
        if (state.secureStorageUnavailable) {
            Note(stringResource(Res.string.remote_settings_storage_unavailable), Modifier.testTag(RemoteTags.STORAGE))
        }
        if (state.enabled && !state.secureStorageUnavailable) EnabledContent(state, actions)
    }
}

@Composable
private fun EnabledContent(state: RemoteSettingsUiState, actions: RemoteSettingsActions) {
    val running = state.control as? RemoteControlState.Running
    Note(statusText(state.control), Modifier.testTag(RemoteTags.STATUS))
    if (state.discoverySupported) {
        ToggleRow(
            label = stringResource(Res.string.remote_settings_discovery),
            description = stringResource(Res.string.remote_settings_discovery_desc),
            checked = state.discoveryEnabled,
            onCheckedChange = actions::setDiscoveryEnabled,
            modifier = Modifier.testTag(RemoteTags.SETTINGS_DISCOVERY),
        )
    }
    if (running?.tainted == true) {
        Note(stringResource(Res.string.remote_settings_tainted), Modifier.testTag(RemoteTags.TAINTED))
    }
    ActionRow(
        label = stringResource(Res.string.remote_settings_link_code),
        onClick = actions::openLinkCode,
        modifier = Modifier.testTag(RemoteTags.SETTINGS_LINK_CODE),
    )
    Heading(stringResource(Res.string.remote_settings_connected))
    val connected = running?.connected.orEmpty()
    if (connected.isEmpty()) Note(stringResource(Res.string.remote_settings_none_connected))
    connected.forEach { device ->
        val waiting = device.id in state.pending
        val name = device.displayName()
        val text = if (waiting) stringResource(Res.string.remote_settings_device_waiting, name) else name
        Note(text, Modifier.testTag(RemoteTags.connected(device.id.value)))
    }
    Heading(stringResource(Res.string.remote_settings_approved))
    val approved = running?.approved.orEmpty()
    if (approved.isEmpty()) Note(stringResource(Res.string.remote_settings_none_approved))
    approved.forEach { device ->
        ActionRow(
            label = stringResource(Res.string.remote_settings_forget, device.displayName()),
            onClick = { actions.forget(device.id) },
            modifier = Modifier.testTag(RemoteTags.forget(device.id.value)),
        )
    }
    ActionRow(
        label = stringResource(Res.string.remote_settings_reset),
        description = stringResource(Res.string.remote_settings_reset_desc),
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

/** Focusable row with the settings look: focus ring, label, optional description, disabled state. */
@Suppress("LongParameterList")
@Composable
private fun RowSurface(
    enabled: Boolean,
    interaction: Modifier.() -> Modifier,
    modifier: Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = TelvyTheme.shapes.medium
    Row(
        modifier = modifier
            .fillMaxWidth()
            .focusHighlight(shape, focusedScale = 1.02f)
            .alpha(if (enabled) 1f else DisabledAlpha)
            .clip(shape)
            .background(TelvyTheme.colors.surfaceVariant, shape)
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
private fun RowScope.Texts(label: String, description: String?) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.xs)) {
        TelvyText(label, style = TelvyTheme.typography.bodyLarge, color = TelvyTheme.colors.onSurface)
        if (description != null) {
            TelvyText(description, style = TelvyTheme.typography.bodyMedium, color = TelvyTheme.colors.onSurfaceVariant)
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
) {
    val stateText = stringResource(if (checked) Res.string.settings_state_on else Res.string.settings_state_off)
    RowSurface(
        enabled = enabled,
        interaction = {
            toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = null,
                indication = null,
                onValueChange = onCheckedChange,
            ).semantics { stateDescription = stateText }
        },
        modifier = modifier,
    ) {
        Texts(label, description)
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
                stateText,
                style = TelvyTheme.typography.labelLarge,
                color = if (checked) colors.onPrimary else colors.onSurface,
            )
        }
    }
}

@Composable
private fun ActionRow(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, description: String? = null) {
    RowSurface(
        enabled = true,
        interaction = {
            clickable(role = Role.Button, interactionSource = null, indication = null, onClick = onClick)
        },
        modifier = modifier,
    ) {
        Texts(label, description)
    }
}

@Composable
private fun Note(text: String, modifier: Modifier = Modifier) {
    TelvyText(
        text,
        style = TelvyTheme.typography.bodyMedium,
        color = TelvyTheme.colors.onSurfaceVariant,
        modifier = modifier.padding(horizontal = TelvyTheme.spacing.s),
    )
}

@Composable
private fun Heading(text: String) {
    TelvyText(
        text,
        style = TelvyTheme.typography.titleMedium,
        modifier = Modifier.padding(top = TelvyTheme.spacing.s, start = TelvyTheme.spacing.s),
    )
}

/** The V9-sanitized name, or the localized "Unknown device" when it is empty. */
@Composable
internal fun RemoteDevice.displayName(): String =
    name.ifEmpty { stringResource(Res.string.remote_unknown_device) }
