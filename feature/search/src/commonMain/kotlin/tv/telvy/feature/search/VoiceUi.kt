package tv.telvy.feature.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_cancel
import tv.telvy.core.resources.action_retry
import tv.telvy.core.resources.search_voice_button
import tv.telvy.core.resources.search_voice_continue
import tv.telvy.core.resources.search_voice_error_audio
import tv.telvy.core.resources.search_voice_error_busy
import tv.telvy.core.resources.search_voice_error_network
import tv.telvy.core.resources.search_voice_error_other
import tv.telvy.core.resources.search_voice_listening
import tv.telvy.core.resources.search_voice_no_match
import tv.telvy.core.resources.search_voice_open_settings
import tv.telvy.core.resources.search_voice_permission_blocked
import tv.telvy.core.resources.search_voice_permission_denied
import tv.telvy.core.resources.search_voice_rationale
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.TelvyIconButton
import tv.telvy.core.ui.component.ScreenBackHandler
import tv.telvy.core.ui.component.TelvyNotice
import tv.telvy.core.ui.component.TelvyTone
import tv.telvy.feature.search.voice.VoiceError
import androidx.compose.runtime.key as composeKey

// Voice input UI of the Search screen (voice-search §3.2): mic button, inline panel, Back handling.

private val VoiceBackKeys = setOf(Key.Back, Key.Escape)

internal val VoiceUiState.hasPanel: Boolean
    get() = this is VoiceUiState.Listening || this == VoiceUiState.Rationale ||
        this == VoiceUiState.PermissionBlocked || this is VoiceUiState.Failed

/**
 * Voice side effects of the shown Search screen (voice-search §3.2): availability re-evaluated and requests handled
 * on entry, a running session cancelled on leaving, and focus back on the mic button when the panel (which held
 * focus) closes (not on phones).
 */
@Composable
internal fun VoiceEffects(
    viewModel: SearchViewModel,
    voice: VoiceUiState,
    deviceType: DeviceType,
    mic: FocusRequester,
) {
    LaunchedEffect(viewModel) {
        viewModel.refreshVoiceAvailability()
        viewModel.handleRequests()
    }
    DisposableEffect(viewModel) { onDispose { viewModel.cancelVoice() } }
    val panelShown = voice.hasPanel
    // §3.2 Back on the panel, for a Back that never arrives as a key event (Android 16+): cancel, stay on Search.
    ScreenBackHandler(enabled = panelShown, onBack = viewModel::cancelVoice)
    val returnFocus = voice != VoiceUiState.Hidden && deviceType != DeviceType.Phone
    var wasShown by remember { mutableStateOf(false) }
    LaunchedEffect(panelShown) {
        if (wasShown && !panelShown && returnFocus) mic.requestFocus()
        wasShown = panelShown
    }
}

/** Back on the voice panel cancels/dismisses it before it reaches the app's back handling (§3.2). */
internal fun Modifier.voicePanelBack(viewModel: SearchViewModel): Modifier = onKeyEvent { event ->
    if (!viewModel.state.value.voice.hasPanel || event.key !in VoiceBackKeys) return@onKeyEvent false
    if (event.type == KeyEventType.KeyUp) viewModel.cancelVoice()
    true
}

/** The mic as a round [TelvyIconButton] (screens-restyle §3.6): same tag and description, still the field row's end. */
@Composable
internal fun MicButton(viewModel: SearchViewModel, mic: FocusRequester) {
    TelvyIconButton(
        icon = TelvyIcon.Mic,
        contentDescription = stringResource(Res.string.search_voice_button),
        onClick = viewModel::startVoice,
        modifier = Modifier.testTag(SearchTags.VOICE_BUTTON).focusRequester(mic),
    )
}

/**
 * The listening panel (screens-restyle §3.6): a [TelvyNotice] (Info; Warning while the permission is blocked; Error
 * for a failure) with the level indicator and the panel buttons as its actions. Only the panel kind reaches
 * [VoicePanelContent]; the level is read in the draw phase, so level changes do not recompose the panel (AC-30).
 * [onCompose] is passed on as the panel's test hook.
 */
@Composable
internal fun VoicePanel(
    state: SearchUiState,
    viewModel: SearchViewModel,
    modifier: Modifier = Modifier,
    onCompose: () -> Unit = {},
) {
    val voice = state.voice
    if (!voice.hasPanel) {
        if (state.voicePermissionDenied) {
            TelvyText(
                stringResource(Res.string.search_voice_permission_denied),
                color = TelvyTheme.colors.onSurfaceVariant,
                modifier = modifier.testTag(SearchTags.VOICE_DENIED),
            )
        }
        return
    }
    val level = rememberUpdatedState((voice as? VoiceUiState.Listening)?.level ?: 0f)
    // Remembered by equality: the same kind instance keeps VoicePanelContent skippable while only the level changes.
    val kind = voice.panelKind()
    val stableKind = remember(kind) { kind }
    VoicePanelContent(
        stableKind,
        level = { level.value },
        viewModel = viewModel,
        modifier = modifier,
        onCompose = onCompose,
    )
}

/** [onCompose] is called after each composition of the panel content (test hook of AC-30). */
@Composable
internal fun VoicePanelContent(
    kind: VoiceUiState,
    level: () -> Float,
    viewModel: SearchViewModel,
    modifier: Modifier = Modifier,
    onCompose: () -> Unit = {},
) {
    SideEffect(onCompose)
    val first = remember { FocusRequester() }
    val cancel = Res.string.action_cancel
    TelvyNotice(
        text = stringResource(kind.message),
        modifier = modifier
            .fillMaxWidth()
            .testTag(SearchTags.VOICE_PANEL)
            .dpadFocusGroup(restoreFocus = false),
        tone = kind.tone,
    ) {
        if (kind is VoiceUiState.Listening) VoiceLevel(level, Modifier.weight(1f))
        // key(kind::class): a new panel kind gets its own initial focus.
        composeKey(kind::class) {
            when (kind) {
                is VoiceUiState.Listening -> Unit
                VoiceUiState.Rationale -> PanelButton(
                    Res.string.search_voice_continue,
                    viewModel::confirmVoiceRationale,
                    Modifier.testTag(SearchTags.VOICE_CONTINUE).initialFocus(first),
                )
                VoiceUiState.PermissionBlocked -> PanelButton(
                    Res.string.search_voice_open_settings,
                    viewModel::openMicSettings,
                    Modifier.testTag(SearchTags.VOICE_SETTINGS).initialFocus(first),
                )
                is VoiceUiState.Failed -> PanelButton(
                    Res.string.action_retry,
                    viewModel::startVoice,
                    Modifier.testTag(SearchTags.VOICE_RETRY).initialFocus(first),
                )
                VoiceUiState.Hidden, VoiceUiState.Idle -> Unit
            }
            val cancelModifier = Modifier.testTag(SearchTags.VOICE_CANCEL)
            PanelButton(
                cancel,
                viewModel::cancelVoice,
                if (kind is VoiceUiState.Listening) cancelModifier.initialFocus(first) else cancelModifier,
                style = TelvyButtonStyle.Secondary,
            )
        }
    }
}

/** The panel without its per-frame data (level, partial text): equal for the whole listening session. */
private fun VoiceUiState.panelKind(): VoiceUiState =
    if (this is VoiceUiState.Listening) VoiceUiState.Listening(partial = "", level = 0f) else this

private val VoiceUiState.tone: TelvyTone
    get() = when (this) {
        VoiceUiState.PermissionBlocked -> TelvyTone.Warning
        is VoiceUiState.Failed -> TelvyTone.Error
        else -> TelvyTone.Info
    }

@Composable
private fun PanelButton(
    label: StringResource,
    onClick: () -> Unit,
    modifier: Modifier,
    style: TelvyButtonStyle = TelvyButtonStyle.Primary,
) {
    TelvyButton(onClick = onClick, style = style, modifier = modifier) { TelvyText(stringResource(label)) }
}

/** Level as a pill bar in `primary` over an `outlineStrong` track, drawn from [level] in the draw phase only. */
@Composable
private fun VoiceLevel(level: () -> Float, modifier: Modifier) {
    val track = TelvyTheme.colors.outlineStrong
    val fill = TelvyTheme.colors.primary
    Box(
        modifier
            .height(TelvyTheme.spacing.xs)
            .testTag(SearchTags.VOICE_LEVEL)
            .drawBehind {
                val radius = CornerRadius(size.height / 2)
                drawRoundRect(track, cornerRadius = radius)
                val width = size.width * level().coerceIn(0f, 1f)
                if (width > 0f) drawRoundRect(fill, size = Size(width, size.height), cornerRadius = radius)
            },
    )
}

private val VoiceUiState.message: StringResource
    get() = when (this) {
        VoiceUiState.Rationale -> Res.string.search_voice_rationale
        VoiceUiState.PermissionBlocked -> Res.string.search_voice_permission_blocked
        is VoiceUiState.Failed -> when (error) {
            VoiceError.NoMatch, VoiceError.Timeout -> Res.string.search_voice_no_match
            VoiceError.Network -> Res.string.search_voice_error_network
            VoiceError.Busy -> Res.string.search_voice_error_busy
            VoiceError.Audio -> Res.string.search_voice_error_audio
            VoiceError.PermissionDenied, VoiceError.Unavailable, VoiceError.Other -> Res.string.search_voice_error_other
        }
        else -> Res.string.search_voice_listening
    }
