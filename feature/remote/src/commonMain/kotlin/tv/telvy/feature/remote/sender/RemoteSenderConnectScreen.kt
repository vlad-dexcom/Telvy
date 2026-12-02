package tv.telvy.feature.remote.sender

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.safeContentPadding
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.remote_link_back
import tv.telvy.core.resources.remote_sender_cancel
import tv.telvy.core.resources.remote_sender_code_help
import tv.telvy.core.resources.remote_sender_code_label
import tv.telvy.core.resources.remote_sender_code_title
import tv.telvy.core.resources.remote_sender_connect
import tv.telvy.core.resources.remote_sender_connect_named
import tv.telvy.core.resources.remote_sender_connect_title
import tv.telvy.core.resources.remote_sender_connecting
import tv.telvy.core.resources.remote_sender_discovered_title
import tv.telvy.core.resources.remote_sender_discovery_denied
import tv.telvy.core.resources.remote_sender_discovery_empty
import tv.telvy.core.resources.remote_sender_discovery_error
import tv.telvy.core.resources.remote_sender_discovery_no_lan
import tv.telvy.core.resources.remote_sender_error_code_not_found
import tv.telvy.core.resources.remote_sender_error_generic
import tv.telvy.core.resources.remote_sender_error_invalid_code
import tv.telvy.core.resources.remote_sender_error_network
import tv.telvy.core.resources.remote_sender_error_rate_limited
import tv.telvy.core.resources.remote_sender_forget_named
import tv.telvy.core.resources.remote_sender_no_response
import tv.telvy.core.resources.remote_sender_remember
import tv.telvy.core.resources.remote_sender_remember_unavailable
import tv.telvy.core.resources.remote_sender_saved_title
import tv.telvy.core.resources.remote_sender_search_again
import tv.telvy.core.resources.remote_sender_searching
import tv.telvy.core.resources.remote_sender_try_again
import tv.telvy.core.resources.remote_sender_waiting_body
import tv.telvy.core.resources.remote_sender_waiting_title
import tv.telvy.core.ui.SectionHeader
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.TelvyIconButton
import tv.telvy.core.ui.component.ScreenBackHandler
import tv.telvy.core.ui.component.TelvyActionRow
import tv.telvy.core.ui.component.TelvyNotice
import tv.telvy.core.ui.component.TelvyRowNote
import tv.telvy.core.ui.component.TelvyToggleRow
import tv.telvy.core.ui.component.TelvyTone
import tv.telvy.data.remote.api.sender.DiscoveryState
import tv.telvy.data.remote.api.sender.DiscoveryUnavailableReason
import tv.telvy.data.remote.api.sender.SenderError

/**
 * Full screen "Connect to TV" (route `RemoteSenderConnectRoute`, remote-sender §3.7): saved TVs, TVs on this Wi-Fi
 * (searching only while the screen is shown, §3.4), the 12-digit code, "Remember this TV", then the waiting state
 * until the TV allows the phone ([onConnected]) or does not respond (Try again / Cancel). Back while connecting or
 * waiting cancels the attempt.
 */
@Composable
public fun RemoteSenderConnectScreen(viewModel: SenderConnectViewModel, onConnected: () -> Unit, onBack: () -> Unit) {
    val state by viewModel.state.collectAsState()
    val connected by rememberUpdatedState(onConnected)
    DisposableEffect(viewModel) {
        viewModel.startDiscovery()
        onDispose { viewModel.stopDiscovery() }
    }
    LaunchedEffect(state.phase) {
        if (state.phase == ConnectPhase.Connected) {
            viewModel.onConnectedHandled()
            connected()
        }
    }
    ScreenBackHandler(enabled = state.phase != ConnectPhase.Browsing, onBack = viewModel::cancel)
    val spacing = TelvyTheme.spacing
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(safeContentPadding).padding(spacing.m)
            .testTag(RemoteSenderTags.CONNECT_SCREEN),
        verticalArrangement = Arrangement.spacedBy(spacing.m),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.s)) {
            TelvyIconButton(TelvyIcon.ArrowBack, stringResource(Res.string.remote_link_back), onClick = onBack)
            TelvyText(
                stringResource(Res.string.remote_sender_connect_title),
                style = TelvyTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
        }
        when (val phase = state.phase) {
            ConnectPhase.Browsing, ConnectPhase.Connected -> Browsing(state, viewModel)
            is ConnectPhase.Connecting -> Progress(
                stringResource(Res.string.remote_sender_connecting, phase.name.orEmpty()),
                null,
                viewModel,
            )
            is ConnectPhase.Waiting -> Progress(
                stringResource(Res.string.remote_sender_waiting_title, state.phoneName),
                stringResource(Res.string.remote_sender_waiting_body, phase.name),
                viewModel,
                Modifier.testTag(RemoteSenderTags.WAITING),
            )
            is ConnectPhase.NoResponse -> NoResponse(viewModel)
        }
    }
}

@Composable
private fun ColumnScope.Browsing(state: SenderConnectUiState, viewModel: SenderConnectViewModel) {
    val spacing = TelvyTheme.spacing
    if (state.saved.isNotEmpty()) {
        SectionHeader(stringResource(Res.string.remote_sender_saved_title))
        Column(Modifier.testTag(RemoteSenderTags.SAVED), verticalArrangement = Arrangement.spacedBy(spacing.s)) {
            state.saved.forEachIndexed { index, screen ->
                TelvyActionRow(
                    label = screen.name,
                    description = stringResource(Res.string.remote_sender_connect_named, screen.name),
                    onClick = { viewModel.connect(screen.id) },
                    modifier = Modifier.testTag(RemoteSenderTags.saved(index)),
                    leading = { TelvyIcon(TelvyIcon.Tv, contentDescription = null) },
                    trailing = {
                        TelvyIconButton(
                            TelvyIcon.Delete,
                            stringResource(Res.string.remote_sender_forget_named, screen.name),
                            onClick = { viewModel.forget(screen.id) },
                            modifier = Modifier.testTag(RemoteSenderTags.forgetSaved(index)),
                        )
                    },
                )
            }
        }
    }
    SectionHeader(stringResource(Res.string.remote_sender_discovered_title))
    Discovered(state.discovery, viewModel)
    SectionHeader(stringResource(Res.string.remote_sender_code_title))
    TelvyText(stringResource(Res.string.remote_sender_code_help), style = TelvyTheme.typography.bodyMedium)
    val label = stringResource(Res.string.remote_sender_code_label)
    CodeField(state.code, label, viewModel::setCode)
    val error = state.error
    if (error != null) {
        TelvyNotice(
            stringResource(error.message()),
            modifier = Modifier.fillMaxWidth().testTag(RemoteSenderTags.CODE_ERROR),
            tone = TelvyTone.Error,
            liveRegion = true,
        )
    }
    TelvyButton(
        onClick = viewModel::connectWithCode,
        enabled = state.codeComplete,
        modifier = Modifier.testTag(RemoteSenderTags.CODE_CONNECT),
    ) { TelvyText(stringResource(Res.string.remote_sender_connect)) }
    TelvyToggleRow(
        label = stringResource(Res.string.remote_sender_remember),
        checked = state.remember,
        onCheckedChange = viewModel::setRemember,
        enabled = state.canRemember,
        modifier = Modifier.testTag(RemoteSenderTags.REMEMBER),
    )
    if (!state.canRemember) {
        TelvyRowNote(
            stringResource(Res.string.remote_sender_remember_unavailable),
            Modifier.testTag(RemoteSenderTags.REMEMBER_UNAVAILABLE),
        )
    }
}

@Composable
private fun Discovered(discovery: DiscoveryState?, viewModel: SenderConnectViewModel) {
    val spacing = TelvyTheme.spacing
    Column(Modifier.testTag(RemoteSenderTags.DISCOVERED), verticalArrangement = Arrangement.spacedBy(spacing.s)) {
        when (discovery) {
            null, DiscoveryState.Searching -> Searching()
            is DiscoveryState.Found -> {
                discovery.screens.forEachIndexed { index, screen ->
                    TelvyActionRow(
                        label = screen.name,
                        description = stringResource(Res.string.remote_sender_connect_named, screen.name),
                        onClick = { viewModel.connect(screen) },
                        modifier = Modifier.testTag(RemoteSenderTags.discovered(index)),
                        leading = { TelvyIcon(TelvyIcon.Tv, contentDescription = null) },
                    )
                }
                if (discovery.searching) {
                    Searching()
                } else {
                    if (discovery.screens.isEmpty()) DiscoveryMessage(Res.string.remote_sender_discovery_empty)
                    SearchAgain(viewModel)
                }
            }
            is DiscoveryState.Unavailable -> {
                DiscoveryMessage(
                    when (discovery.reason) {
                        DiscoveryUnavailableReason.NoLanInterface -> Res.string.remote_sender_discovery_no_lan
                        DiscoveryUnavailableReason.PermissionDenied -> Res.string.remote_sender_discovery_denied
                        DiscoveryUnavailableReason.Error -> Res.string.remote_sender_discovery_error
                    },
                )
                SearchAgain(viewModel)
            }
        }
    }
}

@Composable
private fun Searching() {
    TelvyText(
        stringResource(Res.string.remote_sender_searching),
        style = TelvyTheme.typography.bodyMedium,
        color = TelvyTheme.colors.onSurfaceMuted,
        modifier = Modifier.testTag(RemoteSenderTags.SEARCHING).semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun DiscoveryMessage(text: StringResource) {
    TelvyText(
        stringResource(text),
        style = TelvyTheme.typography.bodyMedium,
        modifier = Modifier.testTag(RemoteSenderTags.DISCOVERY_MESSAGE),
    )
}

@Composable
private fun SearchAgain(viewModel: SenderConnectViewModel) {
    TelvyButton(
        onClick = viewModel::searchAgain,
        style = TelvyButtonStyle.Secondary,
        modifier = Modifier.testTag(RemoteSenderTags.SEARCH_AGAIN),
    ) { TelvyText(stringResource(Res.string.remote_sender_search_again)) }
}

@Composable
private fun Progress(title: String, body: String?, viewModel: SenderConnectViewModel, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
    ) {
        TelvyText(title, style = TelvyTheme.typography.titleMedium)
        body?.let { TelvyText(it, style = TelvyTheme.typography.bodyLarge) }
    }
    CancelButton(viewModel)
}

@Composable
private fun NoResponse(viewModel: SenderConnectViewModel) {
    TelvyNotice(
        stringResource(Res.string.remote_sender_no_response),
        modifier = Modifier.fillMaxWidth().testTag(RemoteSenderTags.NO_RESPONSE),
        tone = TelvyTone.Warning,
        liveRegion = true,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s)) {
        TelvyButton(onClick = viewModel::tryAgain, modifier = Modifier.testTag(RemoteSenderTags.TRY_AGAIN)) {
            TelvyText(stringResource(Res.string.remote_sender_try_again))
        }
        CancelButton(viewModel)
    }
}

@Composable
private fun CancelButton(viewModel: SenderConnectViewModel) {
    TelvyButton(
        onClick = viewModel::cancel,
        style = TelvyButtonStyle.Secondary,
        modifier = Modifier.testTag(RemoteSenderTags.CANCEL),
    ) { TelvyText(stringResource(Res.string.remote_sender_cancel)) }
}

private fun SenderError.message(): StringResource = when (this) {
    SenderError.InvalidCode -> Res.string.remote_sender_error_invalid_code
    SenderError.CodeNotFound -> Res.string.remote_sender_error_code_not_found
    SenderError.Network -> Res.string.remote_sender_error_network
    SenderError.RateLimited -> Res.string.remote_sender_error_rate_limited
    else -> Res.string.remote_sender_error_generic
}
