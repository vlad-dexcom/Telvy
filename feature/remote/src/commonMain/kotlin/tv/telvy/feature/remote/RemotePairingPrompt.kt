package tv.telvy.feature.remote

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.DpadDirection
import tv.telvy.core.designsystem.focus.dpadFocusTrap
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.remote_prompt_allow
import tv.telvy.core.resources.remote_prompt_body
import tv.telvy.core.resources.remote_prompt_deny
import tv.telvy.core.resources.remote_prompt_deny_caption
import tv.telvy.core.resources.remote_prompt_spoof_warning
import tv.telvy.core.resources.remote_prompt_title
import tv.telvy.core.ui.component.LocalModalOpen
import tv.telvy.core.ui.component.rememberModalLayer
import tv.telvy.data.remote.api.PairingRequest
import tv.telvy.data.remote.api.RemoteControl
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Presses within this time after the prompt appeared are ignored (a key already in flight must not approve). */
internal val PromptInputGuard: Duration = 1.seconds

/** Without any input for this long, the prompt is dismissed (P9: commands stay blocked). */
internal val PromptTimeout: Duration = 60.seconds

private val PromptMaxWidth = 640.dp

/**
 * Rendered once at the root of TelvyApp, above the NavHost; shows the oldest pending request as a modal dialog
 * (remote-control §3.8). Focus starts on **Deny** and is trapped in the dialog; presses in the first second are
 * ignored; Back and 60 s without input dismiss. Keys other than D-pad moves never reach the screen below.
 */
@Composable
public fun RemotePairingPrompt(remote: RemoteControl, modifier: Modifier = Modifier) {
    val requests by remote.pairingRequests.collectAsState()
    val request = requests.firstOrNull() ?: return
    key(request.id) { PromptDialog(request, remote, modifier) }
}

@Composable
private fun PromptDialog(request: PairingRequest, remote: RemoteControl, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    var armed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var inputs by remember { mutableIntStateOf(0) }
    val act: (suspend () -> Unit) -> Unit = { block ->
        if (armed && !busy) {
            busy = true
            scope.launch {
                try {
                    block()
                } finally {
                    busy = false
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        delay(PromptInputGuard)
        armed = true
    }
    LaunchedEffect(inputs) {
        delay(PromptTimeout)
        busy = true
        remote.dismiss(request.id)
    }
    val deny = remember { FocusRequester() }
    // screens-restyle §3.1/§3.10: a modal layer above every TelvyDialog/TelvySheet, so those yield focus to it.
    val modals = LocalModalOpen.current
    val layer = rememberModalLayer(alwaysOnTop = true)
    Box(
        modifier
            .fillMaxSize()
            .background(TelvyTheme.colors.scrim)
            // The screen below may request focus while the prompt is open (e.g. the player overlay): take it back.
            .onFocusChanged { focus ->
                if (!focus.hasFocus && modals.isTop(layer)) {
                    scope.launch {
                        withFrameNanos { }
                        runCatching { deny.requestFocus() }
                    }
                }
            }
            .promptInput(onInput = { inputs++ }, onBack = { act { remote.dismiss(request.id) } })
            .dpadFocusTrap(DpadDirection.Up, DpadDirection.Down, DpadDirection.Left, DpadDirection.Right)
            .testTag(RemoteTags.PROMPT),
        contentAlignment = Alignment.Center,
    ) {
        PromptCard(
            request = request,
            deny = deny,
            onDeny = { act { remote.deny(request.id) } },
            onAllow = { act { remote.approve(request.id) } },
        )
    }
}

@Composable
private fun PromptCard(request: PairingRequest, deny: FocusRequester, onDeny: () -> Unit, onAllow: () -> Unit) {
    Column(
        Modifier
            .widthIn(max = PromptMaxWidth)
            .background(TelvyTheme.colors.surface, TelvyTheme.shapes.medium)
            .padding(TelvyTheme.spacing.l)
            .semantics { liveRegion = LiveRegionMode.Assertive },
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
    ) {
        TelvyText(
            stringResource(Res.string.remote_prompt_title, request.device.displayName()),
            style = TelvyTheme.typography.titleMedium,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag(RemoteTags.PROMPT_TITLE),
        )
        TelvyText(stringResource(Res.string.remote_prompt_body), style = TelvyTheme.typography.bodyMedium)
        if (request.claimsApprovedId) {
            TelvyText(
                stringResource(Res.string.remote_prompt_spoof_warning),
                style = TelvyTheme.typography.bodyMedium,
                color = TelvyTheme.colors.error,
                modifier = Modifier.testTag(RemoteTags.PROMPT_WARNING),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m)) {
            Column(verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.xs)) {
                TelvyButton(
                    onClick = onDeny,
                    modifier = Modifier.testTag(RemoteTags.DENY).initialFocus(deny),
                ) {
                    TelvyText(stringResource(Res.string.remote_prompt_deny))
                }
                TelvyText(
                    stringResource(Res.string.remote_prompt_deny_caption),
                    style = TelvyTheme.typography.bodyMedium,
                    color = TelvyTheme.colors.onSurfaceVariant,
                )
            }
            TelvyButton(
                onClick = onAllow,
                style = TelvyButtonStyle.Secondary,
                modifier = Modifier.testTag(RemoteTags.ALLOW),
            ) {
                TelvyText(stringResource(Res.string.remote_prompt_allow))
            }
        }
    }
}

/**
 * Any key or pointer input restarts the timeout ([onInput]); Back dismisses on KeyUp. D-pad moves bubble to the root's
 * focus navigation (trapped in the dialog); no other key reaches the screen below (e.g. the player's media keys).
 */
private fun Modifier.promptInput(onInput: () -> Unit, onBack: () -> Unit): Modifier = this
    .pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent()
                onInput()
            }
        }
    }
    .onPreviewKeyEvent {
        onInput()
        false
    }
    .onKeyEvent { event ->
        when {
            event.key in BackKeys -> {
                if (event.type == KeyEventType.KeyUp) onBack()
                true
            }
            DpadDirection.fromKey(event.key) != null -> false
            else -> true
        }
    }

private val BackKeys = setOf(Key.Back, Key.Escape)
