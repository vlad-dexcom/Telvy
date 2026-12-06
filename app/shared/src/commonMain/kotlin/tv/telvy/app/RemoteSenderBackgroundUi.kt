package tv.telvy.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.navigation.NavController
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.mp.KoinPlatform
import tv.telvy.core.navigation.RemoteSenderControlRoute
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.remote_sender_notifications_continue
import tv.telvy.core.resources.remote_sender_notifications_not_now
import tv.telvy.core.resources.remote_sender_notifications_rationale
import tv.telvy.core.ui.component.TelvyDialog
import tv.telvy.core.ui.component.TelvyDialogActions
import tv.telvy.data.remote.api.sender.SenderState

// remote-sender §3.13 (PR-S3): the app-side parts of background control placed with SenderOverlays.

/** §3.13: the notification's content intent opens the remote screen only while the sender is `Connected`. */
@Composable
internal fun SenderOpenRequestsEffect(ui: SenderUi, navController: NavController) {
    val requests = remember { KoinPlatform.getKoin().getOrNull<SenderOpenRequests>() } ?: return
    LaunchedEffect(requests, navController) {
        requests.pending.collect {
            if (requests.take() && ui.control.state.value.sender is SenderState.Connected) {
                navController.navigate(RemoteSenderControlRoute) { launchSingleTop = true }
            }
        }
    }
}

/**
 * §3.13 (AC-S62): at the first `Active` connection on Android 13+, a one-line rationale, then the system dialog.
 * Asked once: Continue or Not now both end the prompts for good.
 */
@Composable
internal fun SenderNotificationPrompt(ui: SenderUi) {
    val gate = remember { KoinPlatform.getKoin().getOrNull<NotificationPermissionGate>() } ?: return
    val state by ui.control.state.collectAsState()
    var show by remember { mutableStateOf(false) }
    val active = state.sender.controlsEnabled
    LaunchedEffect(active) {
        if (active && gate.shouldAsk()) show = true
    }
    if (!show) return
    val focus = remember { FocusRequester() }
    TelvyDialog(
        title = stringResource(Res.string.remote_sender_notifications_rationale),
        defaultFocus = focus,
        onDismissRequest = {
            gate.decline()
            show = false
        },
        modifier = Modifier.testTag(SenderPromptTags.NOTIFICATIONS),
    ) {
        TelvyDialogActions(
            dismissLabel = stringResource(Res.string.remote_sender_notifications_not_now),
            onDismiss = {
                gate.decline()
                show = false
            },
            dismissModifier = Modifier.testTag(SenderPromptTags.NOT_NOW),
            confirmLabel = stringResource(Res.string.remote_sender_notifications_continue),
            onConfirm = {
                show = false
                ui.scope.launch { gate.request() }
            },
            confirmModifier = Modifier.testTag(SenderPromptTags.CONTINUE).focusRequester(focus),
        )
    }
}

internal object SenderPromptTags {
    const val NOTIFICATIONS = "sender_notifications_prompt"
    const val CONTINUE = "sender_notifications_continue"
    const val NOT_NOW = "sender_notifications_not_now"
}
