package tv.telvy.feature.update

import tv.telvy.core.designsystem.adaptive.safeContentPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyError
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.focusHighlight
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_cancel
import tv.telvy.core.resources.update_available_version
import tv.telvy.core.resources.update_check
import tv.telvy.core.resources.update_checking
import tv.telvy.core.resources.update_close
import tv.telvy.core.resources.update_download_and_install
import tv.telvy.core.resources.update_downloading
import tv.telvy.core.resources.update_install
import tv.telvy.core.resources.update_install_closes_app
import tv.telvy.core.resources.update_installing
import tv.telvy.core.resources.update_needs_permission
import tv.telvy.core.resources.update_not_configured
import tv.telvy.core.resources.update_open_settings
import tv.telvy.core.resources.update_os_signature_unavailable
import tv.telvy.core.resources.update_permission_instructions
import tv.telvy.core.resources.update_ready
import tv.telvy.core.resources.update_release_notes
import tv.telvy.core.resources.update_size
import tv.telvy.core.resources.update_size_mb
import tv.telvy.core.resources.update_title
import tv.telvy.core.resources.update_up_to_date
import tv.telvy.core.resources.update_verifying
import tv.telvy.data.updater.OsSignatureStatus
import tv.telvy.data.updater.ReleaseInfo
import tv.telvy.data.updater.UpdateState

/**
 * Update screen (updater spec §3.3): release details, plain-text release notes and the primary action of the current
 * [UpdateState], which gets initial focus on TV/Desktop.
 */
@Composable
public fun UpdateScreen(viewModel: UpdateViewModel, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsState()
    Column(
        modifier = modifier
            .fillMaxSize()
            // Once: the shell no longer pads destinations (designsystem-v2 §3.5a).
            .padding(safeContentPadding)
            .padding(TelvyTheme.spacing.l),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
    ) {
        TelvyText(stringResource(Res.string.update_title), style = TelvyTheme.typography.headlineMedium)
        StateContent(state, viewModel, onClose)
    }
}

@Composable
private fun ColumnScope.StateContent(state: UpdateState, viewModel: UpdateViewModel, onClose: () -> Unit) {
    when (state) {
        UpdateState.NotConfigured -> {
            Message(Res.string.update_not_configured)
            Actions(Action(Res.string.update_close, UpdateTags.CLOSE, onClose), close = null)
        }
        UpdateState.Idle -> Actions(Action(Res.string.update_check, UpdateTags.CHECK, viewModel::check), onClose)
        UpdateState.Checking -> {
            Message(Res.string.update_checking)
            Actions(Action(Res.string.action_cancel, UpdateTags.CANCEL, viewModel::cancel), onClose)
        }
        is UpdateState.UpToDate -> {
            Message(Res.string.update_up_to_date, state.installed.toString())
            Actions(Action(Res.string.update_check, UpdateTags.CHECK, viewModel::check), onClose)
        }
        is UpdateState.Available -> {
            ReleaseHeader(state.release)
            Actions(
                Action(Res.string.update_download_and_install, UpdateTags.DOWNLOAD, viewModel::download),
                onClose,
            )
            ReleaseNotes(state.release.notes)
        }
        is UpdateState.Downloading -> {
            ReleaseHeader(state.release)
            DownloadProgress(state)
            Actions(Action(Res.string.action_cancel, UpdateTags.CANCEL, viewModel::cancel), onClose)
        }
        is UpdateState.Verifying -> {
            ReleaseHeader(state.release)
            Message(Res.string.update_verifying)
            Actions(Action(Res.string.action_cancel, UpdateTags.CANCEL, viewModel::cancel), onClose)
        }
        is UpdateState.ReadyToInstall -> ReadyToInstall(state, viewModel, onClose)
        UpdateState.NeedsInstallPermission -> NeedsInstallPermission(viewModel, onClose)
        UpdateState.Installing -> {
            Message(Res.string.update_installing)
            Actions(Action(Res.string.update_close, UpdateTags.CLOSE, onClose), close = null)
        }
        is UpdateState.Failed -> {
            val focus = remember(state) { FocusRequester() }
            val deviceType = LocalAdaptiveInfo.current.deviceType
            TelvyError(
                onRetry = viewModel::check,
                message = stringResource(state.error.message()),
                // The group forwards the initial focus request to its only focusable child, the Retry button.
                modifier = Modifier.weight(1f).testTag(UpdateTags.ERROR).initialFocusUnlessPhone(deviceType, focus)
                    .focusGroup(),
            )
            Actions(primary = null, close = onClose)
        }
    }
}

@Composable
private fun ColumnScope.ReadyToInstall(
    state: UpdateState.ReadyToInstall,
    viewModel: UpdateViewModel,
    onClose: () -> Unit,
) {
    ReleaseHeader(state.release)
    Message(Res.string.update_ready)
    if (state.osSignature == OsSignatureStatus.NotAvailable) Message(Res.string.update_os_signature_unavailable)
    // Only Desktop reports an OS signature status; there the installer is started and Telvy exits.
    if (state.osSignature != OsSignatureStatus.NotApplicable) Message(Res.string.update_install_closes_app)
    Actions(Action(Res.string.update_install, UpdateTags.INSTALL, viewModel::install), onClose)
    ReleaseNotes(state.release.notes)
}

@Composable
private fun NeedsInstallPermission(viewModel: UpdateViewModel, onClose: () -> Unit) {
    var showInstructions by remember { mutableStateOf(false) }
    Message(Res.string.update_needs_permission)
    Actions(
        Action(Res.string.update_open_settings, UpdateTags.OPEN_SETTINGS) {
            if (!viewModel.openInstallPermissionSettings()) showInstructions = true
        },
        onClose,
        Action(Res.string.update_install, UpdateTags.INSTALL, viewModel::install),
    )
    if (showInstructions) {
        TelvyText(
            text = stringResource(Res.string.update_permission_instructions),
            modifier = Modifier.testTag(UpdateTags.INSTRUCTIONS),
        )
    }
}

@Composable
private fun ReleaseHeader(release: ReleaseInfo) {
    TelvyText(
        text = stringResource(Res.string.update_available_version, release.version.toString()),
        style = TelvyTheme.typography.titleMedium,
    )
    val size = stringResource(Res.string.update_size_mb, formatMegabytes(release.sizeBytes))
    TelvyText(stringResource(Res.string.update_size, size))
}

@Composable
private fun DownloadProgress(state: UpdateState.Downloading) {
    val fraction = downloadFraction(state.bytesRead, state.release.sizeBytes)
    val percent = "${(fraction * PercentScale).toInt()}%"
    TelvyText(
        text = stringResource(Res.string.update_downloading, percent),
        modifier = Modifier.testTag(UpdateTags.PROGRESS).semantics {
            progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
        },
    )
    Box(Modifier.fillMaxWidth().height(ProgressHeight).background(TelvyTheme.colors.surfaceVariant)) {
        Box(Modifier.fillMaxWidth(fraction).height(ProgressHeight).background(TelvyTheme.colors.primary))
    }
}

/**
 * Release notes as one plain [TelvyText] (never markup, no links, no click semantics) in a focusable column:
 * D-pad Down/Up scroll it while it can scroll in that direction, otherwise focus moves on.
 */
@Composable
private fun ColumnScope.ReleaseNotes(notes: String) {
    if (notes.isBlank()) return
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val step = with(LocalDensity.current) { NotesScrollStep.toPx() }
    TelvyText(stringResource(Res.string.update_release_notes), style = TelvyTheme.typography.titleMedium)
    Box(
        Modifier
            .weight(1f, fill = false)
            .fillMaxWidth()
            .focusHighlight(TelvyTheme.shapes.medium, focusedScale = 1f)
            .onKeyEvent { event ->
                val delta = when {
                    event.type != KeyEventType.KeyDown -> null
                    event.key == Key.DirectionDown && scroll.canScrollForward -> step
                    event.key == Key.DirectionUp && scroll.canScrollBackward -> -step
                    else -> null
                }
                if (delta != null) scope.launch { scroll.scrollBy(delta) }
                delta != null
            }
            .focusable()
            .testTag(UpdateTags.NOTES)
            .verticalScroll(scroll),
    ) {
        TelvyText(
            text = notes,
            modifier = Modifier.padding(TelvyTheme.spacing.s).testTag(UpdateTags.NOTES_TEXT),
        )
    }
}

@Composable
private fun Message(text: StringResource, vararg args: Any) {
    TelvyText(stringResource(text, *args))
}

private class Action(val label: StringResource, val tag: String, val onClick: () -> Unit)

/** [primary] gets initial focus on TV/Desktop; [secondary] and Close (if [close] is set) follow it. */
@Composable
private fun Actions(primary: Action?, close: (() -> Unit)?, secondary: Action? = null) {
    val deviceType = LocalAdaptiveInfo.current.deviceType
    Row(Modifier.dpadFocusGroup(), horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m)) {
        if (primary != null) {
            val focus = remember(primary.tag) { FocusRequester() }
            TelvyButton(
                onClick = primary.onClick,
                modifier = Modifier.testTag(primary.tag).initialFocusUnlessPhone(deviceType, focus),
            ) { TelvyText(stringResource(primary.label)) }
        }
        if (secondary != null) {
            TelvyButton(
                onClick = secondary.onClick,
                style = TelvyButtonStyle.Secondary,
                modifier = Modifier.testTag(secondary.tag),
            ) { TelvyText(stringResource(secondary.label)) }
        }
        if (close != null) {
            TelvyButton(
                onClick = close,
                style = TelvyButtonStyle.Secondary,
                modifier = Modifier.testTag(UpdateTags.CLOSE),
            ) { TelvyText(stringResource(Res.string.update_close)) }
        }
    }
}

/** Initial focus on TV/Desktop (remote or keyboard), none on phones. */
private fun Modifier.initialFocusUnlessPhone(deviceType: DeviceType, focus: FocusRequester): Modifier =
    if (deviceType == DeviceType.Phone) this else initialFocus(focus)

private const val PercentScale = 100
private val ProgressHeight = 8.dp
private val NotesScrollStep = 96.dp
