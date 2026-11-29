package tv.telvy.feature.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyLoading
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.Account
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_cancel
import tv.telvy.core.resources.action_retry
import tv.telvy.core.resources.auth_client_rejected
import tv.telvy.core.resources.auth_close
import tv.telvy.core.resources.auth_code_expired
import tv.telvy.core.resources.auth_code_expires_in
import tv.telvy.core.resources.auth_denied
import tv.telvy.core.resources.auth_get_new_code
import tv.telvy.core.resources.auth_instructions
import tv.telvy.core.resources.auth_open_in_browser
import tv.telvy.core.resources.auth_qr_description
import tv.telvy.core.resources.auth_scan_qr
import tv.telvy.core.resources.auth_storage_unavailable
import tv.telvy.core.resources.auth_title
import tv.telvy.core.resources.auth_too_many_accounts
import tv.telvy.core.resources.error_generic
import tv.telvy.core.resources.error_network
import kotlin.time.Duration

@Composable
public fun SignInScreen(
    viewModel: SignInViewModel,
    onSignedIn: (Account) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val reported = remember { mutableStateOf(false) }
    LaunchedEffect(viewModel) { viewModel.start() }
    LaunchedEffect(state) {
        val success = state as? SignInUiState.Success
        if (success != null && !reported.value) {
            reported.value = true
            onSignedIn(success.account)
        }
    }
    val close = {
        viewModel.cancel()
        onClose()
    }
    SignInContent(
        state = state,
        onRetry = viewModel::retry,
        onClose = close,
        modifier = modifier.onPreviewKeyEvent { event ->
            val back = event.key == Key.Back || event.key == Key.Escape
            if (back && event.type == KeyEventType.KeyUp) close()
            back
        },
    )
}

@Composable
internal fun SignInContent(
    state: SignInUiState,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val adaptive = LocalAdaptiveInfo.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(adaptive.contentPadding)
            .padding(TelvyTheme.spacing.l)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.l, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TelvyText(stringResource(Res.string.auth_title), style = TelvyTheme.typography.headlineMedium)
        when (state) {
            SignInUiState.Loading, is SignInUiState.Success -> TelvyLoading(Modifier.size(LoadingSize))
            is SignInUiState.ShowCode -> ShowCode(state, onClose)
            is SignInUiState.Error -> ErrorContent(state.reason, onRetry, onClose)
        }
    }
}

@Composable
private fun ShowCode(state: SignInUiState.ShowCode, onCancel: () -> Unit) {
    val adaptive = LocalAdaptiveInfo.current
    val qrSide = if (adaptive.deviceType == DeviceType.Tv) TvQrSide else QrSide
    val qr = @Composable {
        QrCodeImage(
            matrix = state.qr,
            contentDescription = stringResource(Res.string.auth_qr_description),
            modifier = Modifier.size(qrSide).testTag(SignInTags.QR),
        )
    }
    if (adaptive.windowSizeClass.width == WindowWidthSizeClass.Compact) {
        Column(
            verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Instructions(state, onCancel)
            qr()
        }
    } else {
        Row(
            horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.xl),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            qr()
            Column(verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m)) {
                Instructions(state, onCancel)
            }
        }
    }
}

@Composable
private fun ColumnScope.Instructions(state: SignInUiState.ShowCode, onCancel: () -> Unit) {
    val deviceType = LocalAdaptiveInfo.current.deviceType
    TelvyText(stringResource(Res.string.auth_instructions, state.verificationUrl))
    TelvyText(
        text = state.userCode,
        style = TelvyTheme.typography.displayLarge,
        modifier = Modifier.testTag(SignInTags.CODE),
    )
    TelvyText(stringResource(Res.string.auth_scan_qr))
    TelvyText(stringResource(Res.string.auth_code_expires_in, formatRemaining(state.remaining)))
    Row(Modifier.dpadFocusGroup(), horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m)) {
        val focus = remember { FocusRequester() }
        TelvyButton(
            onClick = onCancel,
            style = TelvyButtonStyle.Secondary,
            modifier = Modifier.testTag(SignInTags.CANCEL).then(
                if (deviceType == DeviceType.Tv) Modifier.initialFocus(focus) else Modifier,
            ),
        ) { TelvyText(stringResource(Res.string.action_cancel)) }
        if (deviceType != DeviceType.Tv) {
            val uriHandler = LocalUriHandler.current
            TelvyButton(
                onClick = { uriHandler.openUri(state.verificationUrl) },
                modifier = Modifier.testTag(SignInTags.OPEN_BROWSER),
            ) { TelvyText(stringResource(Res.string.auth_open_in_browser)) }
        }
    }
}

@Composable
private fun ErrorContent(reason: SignInErrorReason, onRetry: () -> Unit, onClose: () -> Unit) {
    val message = when (reason) {
        SignInErrorReason.StorageUnavailable -> Res.string.auth_storage_unavailable
        SignInErrorReason.TooManyAccounts -> Res.string.auth_too_many_accounts
        SignInErrorReason.Expired -> Res.string.auth_code_expired
        SignInErrorReason.Denied -> Res.string.auth_denied
        SignInErrorReason.ClientRejected -> Res.string.auth_client_rejected
        SignInErrorReason.Network -> Res.string.error_network
        SignInErrorReason.Unknown -> Res.string.error_generic
    }
    val retryLabel = when (reason) {
        SignInErrorReason.Expired -> Res.string.auth_get_new_code
        SignInErrorReason.Denied, SignInErrorReason.Network, SignInErrorReason.Unknown -> Res.string.action_retry
        else -> null
    }
    val isTv = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
    TelvyText(
        text = stringResource(message),
        style = TelvyTheme.typography.titleMedium.copy(textAlign = TextAlign.Center),
    )
    Row(Modifier.dpadFocusGroup(), horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m)) {
        val focus = remember(reason) { FocusRequester() }
        val initial = if (isTv) Modifier.initialFocus(focus) else Modifier
        if (retryLabel != null) {
            TelvyButton(onClick = onRetry, modifier = Modifier.testTag(SignInTags.RETRY).then(initial)) {
                TelvyText(stringResource(retryLabel))
            }
            TelvyButton(
                onClick = onClose,
                style = TelvyButtonStyle.Secondary,
                modifier = Modifier.testTag(SignInTags.CANCEL),
            ) { TelvyText(stringResource(Res.string.action_cancel)) }
        } else {
            TelvyButton(onClick = onClose, modifier = Modifier.testTag(SignInTags.CLOSE).then(initial)) {
                TelvyText(stringResource(Res.string.auth_close))
            }
        }
    }
}

/** `m:ss`. */
internal fun formatRemaining(remaining: Duration): String {
    val total = remaining.inWholeSeconds.coerceAtLeast(0)
    return "${total / SecondsPerMinute}:${(total % SecondsPerMinute).toString().padStart(2, '0')}"
}

private const val SecondsPerMinute = 60
private val TvQrSide: Dp = 240.dp
private val QrSide: Dp = 180.dp
private val LoadingSize: Dp = 160.dp
