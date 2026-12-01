package tv.telvy.feature.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass
import tv.telvy.core.designsystem.adaptive.safeContentPadding
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyLoading
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.focusBleed
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.ElevationLevel
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.tabularNumbers
import tv.telvy.core.designsystem.theme.telvyElevation
import tv.telvy.core.model.Account
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_cancel
import tv.telvy.core.resources.action_retry
import tv.telvy.core.resources.auth_client_rejected
import tv.telvy.core.resources.auth_close
import tv.telvy.core.resources.auth_code_copied
import tv.telvy.core.resources.auth_code_expired
import tv.telvy.core.resources.auth_code_expires_in
import tv.telvy.core.resources.auth_connection_problem
import tv.telvy.core.resources.auth_copy_code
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
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.component.TelvyNotice
import tv.telvy.core.ui.component.TelvyTone
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@Composable
public fun SignInScreen(
    viewModel: SignInViewModel,
    onSignedIn: (Account) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    LaunchedEffect(viewModel) { viewModel.start() }
    LaunchedEffect(state) {
        if (state is SignInUiState.Success) viewModel.takeSuccess()?.let(onSignedIn)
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
    Column(
        modifier = modifier
            .fillMaxSize()
            // Once: the shell no longer pads destinations (designsystem-v2 §3.5a).
            .padding(safeContentPadding)
            .padding(TelvyTheme.spacing.l)
            .focusBleed(vertical = true)
            .verticalScroll(rememberScrollState())
            .padding(vertical = FocusBleed),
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
        // screens-restyle §3.9: the white plate only adds margin outside the QR's own quiet zone; the QR canvas
        // itself is unchanged (black on white, not clipped, tinted, overlaid or focusable).
        QrPlate {
            QrCodeImage(
                matrix = state.qr,
                contentDescription = stringResource(Res.string.auth_qr_description),
                modifier = Modifier.size(qrSide).testTag(SignInTags.QR),
            )
        }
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
            Column(verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s)) {
                Instructions(state, onCancel)
            }
        }
    }
}

@Composable
private fun ColumnScope.Instructions(state: SignInUiState.ShowCode, onCancel: () -> Unit) {
    val deviceType = LocalAdaptiveInfo.current.deviceType
    val colors = TelvyTheme.colors
    val typography = TelvyTheme.typography
    BasicText(instructionsText(state.verificationUrl), style = typography.bodyLarge.copy(color = colors.onBackground))
    CodeBlock(state.userCode)
    TelvyText(stringResource(Res.string.auth_scan_qr), style = typography.bodyLarge)
    TelvyText(
        stringResource(Res.string.auth_code_expires_in, formatRemaining(state.remaining)),
        style = typography.labelLarge.tabularNumbers(),
        color = if (state.remaining < CountdownWarning) colors.error else colors.onSurfaceVariant,
        modifier = Modifier.testTag(SignInTags.COUNTDOWN),
    )
    if (state.connectionProblem) {
        TelvyNotice(
            text = stringResource(Res.string.auth_connection_problem),
            // At most the dialog width: a full-width notice would stretch the instructions column.
            modifier = Modifier.widthIn(max = NoticeMaxWidth).testTag(SignInTags.CONNECTION_PROBLEM),
            tone = TelvyTone.Warning,
        )
    }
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

/** The instructions with the verification URL in `primary`: plain text, not a link (screens-restyle §3.9). */
@Composable
private fun instructionsText(url: String): AnnotatedString {
    val text = stringResource(Res.string.auth_instructions, url)
    val start = text.indexOf(url)
    val primary = TelvyTheme.colors.primary
    return buildAnnotatedString {
        append(text)
        if (start >= 0) addStyle(SpanStyle(color = primary), start, start + url.length)
    }
}

/**
 * screens-restyle §3.9: the user code on a Level2 block, one line in `displayLarge.tabularNumbers()`, stepping down to
 * `headlineMedium.tabularNumbers()` when it does not fit (never truncated, ellipsized or wrapped), and **Copy code**
 * directly under it.
 */
@Composable
private fun CodeBlock(userCode: String) {
    val spacing = TelvyTheme.spacing
    Column(
        Modifier
            .telvyElevation(ElevationLevel.Level2, TelvyTheme.shapes.large)
            .padding(horizontal = spacing.l, vertical = spacing.m),
        verticalArrangement = Arrangement.spacedBy(spacing.s),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BoxWithConstraints {
            val typography = TelvyTheme.typography
            val measurer = rememberTextMeasurer()
            val style = codeStyles(typography.displayLarge, typography.headlineMedium).firstOrNull { style ->
                !measurer.measure(
                    userCode,
                    style,
                    maxLines = 1,
                    constraints = Constraints(maxWidth = constraints.maxWidth),
                ).hasVisualOverflow
            } ?: typography.headlineMedium.tabularNumbers()
            // An AnnotatedString: its semantics TextLayoutResult is the real layout (AC-45 checks it).
            BasicText(
                text = AnnotatedString(userCode),
                style = style.copy(color = TelvyTheme.colors.onSurface),
                maxLines = 1,
                modifier = Modifier.testTag(SignInTags.CODE),
            )
        }
        CopyCodeButton(userCode)
    }
}

private fun codeStyles(large: TextStyle, small: TextStyle): List<TextStyle> =
    listOf(large.tabularNumbers(), small.tabularNumbers())

/**
 * Copies only the user code shown on screen (never the device code, which never reaches the UI); nothing is logged.
 * The label and icon confirm the copy ("Copied", Check) until the code changes.
 */
@Composable
private fun CopyCodeButton(userCode: String) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember(userCode) { mutableStateOf(false) }
    TelvyButton(
        onClick = {
            scope.launch {
                clipboard.setClipEntry(plainTextClip(userCode))
                copied = true
            }
        },
        style = TelvyButtonStyle.Secondary,
        modifier = Modifier.testTag(SignInTags.COPY_CODE),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TelvyIcon(
                if (copied) TelvyIcon.Check else TelvyIcon.ContentCopy,
                contentDescription = null,
                modifier = Modifier.testTag(if (copied) SignInTags.COPY_ICON_DONE else SignInTags.COPY_ICON),
            )
            TelvyText(stringResource(if (copied) Res.string.auth_code_copied else Res.string.auth_copy_code))
        }
    }
}

@Composable
private fun ErrorContent(reason: SignInErrorReason, onRetry: () -> Unit, onClose: () -> Unit) {
    val retryLabel = reason.retryLabel
    val isTv = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
    // The cards-and-rows state style (icon above a centred titleMedium text), with this screen's own buttons.
    TelvyIcon(
        reason.icon,
        contentDescription = null,
        size = if (isTv) TvStateIconSize else StateIconSize,
        tint = if (reason.isFailure) TelvyTheme.colors.error else TelvyTheme.colors.onSurfaceMuted,
    )
    TelvyText(
        text = stringResource(reason.message),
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

private val SignInErrorReason.message: StringResource
    get() = when (this) {
        SignInErrorReason.StorageUnavailable -> Res.string.auth_storage_unavailable
        SignInErrorReason.TooManyAccounts -> Res.string.auth_too_many_accounts
        SignInErrorReason.Expired -> Res.string.auth_code_expired
        SignInErrorReason.Denied -> Res.string.auth_denied
        SignInErrorReason.ClientRejected -> Res.string.auth_client_rejected
        SignInErrorReason.Network -> Res.string.error_network
        SignInErrorReason.Unknown -> Res.string.error_generic
    }

private val SignInErrorReason.retryLabel: StringResource?
    get() = when (this) {
        SignInErrorReason.Expired -> Res.string.auth_get_new_code
        SignInErrorReason.Denied, SignInErrorReason.Network, SignInErrorReason.Unknown -> Res.string.action_retry
        else -> null
    }

/** Failures use the error state's look; conditions the user cannot fix here use the empty state's. */
private val SignInErrorReason.isFailure: Boolean
    get() = this == SignInErrorReason.Network || this == SignInErrorReason.Unknown || this == SignInErrorReason.Denied

private val SignInErrorReason.icon: TelvyIcon
    get() = when (this) {
        SignInErrorReason.Network -> TelvyIcon.WifiOff
        SignInErrorReason.Denied, SignInErrorReason.Unknown -> TelvyIcon.Error
        SignInErrorReason.Expired -> TelvyIcon.History
        SignInErrorReason.StorageUnavailable, SignInErrorReason.TooManyAccounts,
        SignInErrorReason.ClientRejected -> TelvyIcon.Info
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
private val StateIconSize: Dp = 48.dp
private val NoticeMaxWidth: Dp = 560.dp
private val TvStateIconSize: Dp = 64.dp

/** Under this, the countdown turns to the error colour (screens-restyle §3.9). */
private val CountdownWarning: Duration = 60.seconds
