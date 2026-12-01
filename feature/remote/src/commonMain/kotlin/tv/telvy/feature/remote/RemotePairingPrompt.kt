package tv.telvy.feature.remote

import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.remote_prompt_allow
import tv.telvy.core.resources.remote_prompt_body
import tv.telvy.core.resources.remote_prompt_deny
import tv.telvy.core.resources.remote_prompt_deny_caption
import tv.telvy.core.resources.remote_prompt_spoof_warning
import tv.telvy.core.resources.remote_prompt_title
import tv.telvy.core.ui.component.TelvyDialog
import tv.telvy.core.ui.component.TelvyDialogActions
import tv.telvy.core.ui.component.TelvyNotice
import tv.telvy.core.ui.component.TelvyTone
import tv.telvy.data.remote.api.PairingRequest
import tv.telvy.data.remote.api.RemoteControl
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Presses within this time after the prompt appeared are ignored (a key already in flight must not approve). */
internal val PromptInputGuard: Duration = 1.seconds

/** Without any input for this long, the prompt is dismissed (P9: commands stay blocked). */
internal val PromptTimeout: Duration = 60.seconds

/**
 * Rendered once at the root of TelvyApp, above the NavHost; shows the oldest pending request as a [TelvyDialog]
 * (remote-control §3.8, screens-restyle §3.10). Focus starts on **Deny** and is trapped in the dialog; presses in the
 * first second are ignored; Back and 60 s without input dismiss. Keys other than D-pad moves never reach the screen
 * below. Deny and Allow are both Secondary buttons, Deny first.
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
    // screens-restyle §3.10: TelvyDialog provides the three PR-R2 input guarantees — keys other than D-pad moves never
    // reach the screen below, focus taken by the screen below returns to Deny, and Back before PromptInputGuard does
    // nothing — and `alwaysOnTop` keeps the prompt above every other dialog or sheet. The 1 s guard on Allow/Deny
    // stays here (`act`), and any key or pointer input inside restarts the 60 s timeout.
    TelvyDialog(
        title = stringResource(Res.string.remote_prompt_title, request.device.displayName()),
        defaultFocus = deny,
        onDismissRequest = { act { remote.dismiss(request.id) } },
        modifier = modifier.testTag(RemoteTags.PROMPT),
        dismissOnBack = true,
        inputGuard = PromptInputGuard,
        onUserInput = { inputs++ },
        alwaysOnTop = true,
        notice = if (request.claimsApprovedId) {
            { SpoofWarning() }
        } else {
            null
        },
        body = { PromptBody() },
    ) {
        TelvyDialogActions(
            dismissLabel = stringResource(Res.string.remote_prompt_deny),
            onDismiss = { act { remote.deny(request.id) } },
            dismissModifier = Modifier.testTag(RemoteTags.DENY).focusRequester(deny),
            confirmLabel = stringResource(Res.string.remote_prompt_allow),
            onConfirm = { act { remote.approve(request.id) } },
            confirmModifier = Modifier.testTag(RemoteTags.ALLOW),
            confirmTone = TelvyTone.Warning,
        )
    }
}

/** The spoofing warning (`claimsApprovedId`): a Warning notice above the buttons, never truncated or dismissable. */
@Composable
private fun SpoofWarning() {
    TelvyNotice(
        text = stringResource(Res.string.remote_prompt_spoof_warning),
        tone = TelvyTone.Warning,
        modifier = Modifier.fillMaxWidth().testTag(RemoteTags.PROMPT_WARNING),
    )
}

@Composable
private fun PromptBody() {
    TelvyText(
        stringResource(Res.string.remote_prompt_body),
        style = TelvyTheme.typography.bodyMedium,
        color = TelvyTheme.colors.onSurface,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
    )
    TelvyText(
        stringResource(Res.string.remote_prompt_deny_caption),
        style = TelvyTheme.typography.bodyMedium,
        color = TelvyTheme.colors.onSurfaceVariant,
    )
}
