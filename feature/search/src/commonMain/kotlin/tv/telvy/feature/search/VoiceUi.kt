package tv.telvy.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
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

@Composable
internal fun MicButton(viewModel: SearchViewModel, mic: FocusRequester) {
    TelvyButton(
        onClick = viewModel::startVoice,
        style = TelvyButtonStyle.Secondary,
        modifier = Modifier.testTag(SearchTags.VOICE_BUTTON).focusRequester(mic),
    ) {
        TelvyIcon(TelvyIcon.Mic, contentDescription = stringResource(Res.string.search_voice_button))
    }
}

@Composable
internal fun VoicePanel(state: SearchUiState, viewModel: SearchViewModel) {
    val voice = state.voice
    if (!voice.hasPanel) {
        if (state.voicePermissionDenied) {
            TelvyText(
                stringResource(Res.string.search_voice_permission_denied),
                color = TelvyTheme.colors.onSurfaceVariant,
                modifier = Modifier.testTag(SearchTags.VOICE_DENIED),
            )
        }
        return
    }
    val first = remember { FocusRequester() }
    val cancel = Res.string.action_cancel
    Column(
        Modifier
            .fillMaxWidth()
            .testTag(SearchTags.VOICE_PANEL)
            .border(1.dp, TelvyTheme.colors.onSurfaceVariant, TelvyTheme.shapes.medium)
            .padding(TelvyTheme.spacing.m)
            .dpadFocusGroup(restoreFocus = false),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
    ) {
        TelvyText(stringResource(voice.message))
        if (voice is VoiceUiState.Listening) VoiceLevel(voice.level)
        Row(horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s)) {
            // key(voice::class): a new panel kind gets its own initial focus.
            composeKey(voice::class) {
                when (voice) {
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
                    if (voice is VoiceUiState.Listening) cancelModifier.initialFocus(first) else cancelModifier,
                    style = TelvyButtonStyle.Secondary,
                )
            }
        }
    }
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

@Composable
private fun VoiceLevel(level: Float) {
    val shape = TelvyTheme.shapes.medium
    Box(
        Modifier.fillMaxWidth().height(4.dp).background(TelvyTheme.colors.onSurfaceVariant, shape)
            .testTag(SearchTags.VOICE_LEVEL),
    ) {
        Box(Modifier.fillMaxWidth(level.coerceIn(0f, 1f)).height(4.dp).background(TelvyTheme.colors.primary, shape))
    }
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
