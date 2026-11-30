package tv.telvy.feature.remote

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.remote_notice_connected
import tv.telvy.core.resources.remote_notice_disconnected
import tv.telvy.data.remote.api.RemoteControl
import tv.telvy.data.remote.api.RemoteControlState
import tv.telvy.data.remote.api.RemoteDevice
import tv.telvy.data.remote.api.RemoteDeviceId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** How long a connection notice stays visible. */
internal val NoticeDuration: Duration = 5.seconds

/** One "‹name› connected / disconnected" notice. [serial] makes repeated identical notices distinct. */
internal data class ConnectionNotice(val device: RemoteDevice, val connected: Boolean, val serial: Int)

/**
 * Tracks the approved devices in the lounge that joined silently (§3.4 P3) and turns their arrivals and departures
 * into notices. An ID is never announced during its current stay in the lounge (T5) if it arrived while commands were
 * blocked (`Running.commandsBlocked`: e.g. a rejoin inside the 60 s prompt limit or beyond the pending-request cap,
 * which gets no request) or if it had a pairing request at any time (dismissed: still connected and still on the
 * approved list, possibly an impostor; allowed: the user has just seen it). Leaving the Running state (stop,
 * background, rotation) resets everything without notices.
 */
internal class NoticeTracker {
    private var present: Map<RemoteDeviceId, RemoteDevice>? = null
    private val seen = mutableSetOf<RemoteDeviceId>()
    private val suspicious = mutableSetOf<RemoteDeviceId>()
    private var serial = 0

    @Suppress("ReturnCount")
    fun update(state: RemoteControlState, pendingIds: Set<RemoteDeviceId>): List<ConnectionNotice> {
        val running = state as? RemoteControlState.Running
        if (running == null) {
            present = null
            seen.clear()
            suspicious.clear()
            return emptyList()
        }
        val connectedIds = running.connected.map { it.id }.toSet()
        seen.retainAll(connectedIds)
        suspicious.retainAll(connectedIds)
        if (running.commandsBlocked) suspicious += connectedIds - seen
        seen += connectedIds
        suspicious += pendingIds
        val approved = running.approved.map { it.id }.toSet()
        val now = running.connected.filter { it.id in approved && it.id !in suspicious }.associateBy { it.id }
        val before = present
        present = now
        if (before == null) return emptyList()
        return now.filterKeys { it !in before }.values.map { ConnectionNotice(it, true, ++serial) } +
            before.filterKeys { it !in now }.values.map { ConnectionNotice(it, false, ++serial) }
    }
}

/**
 * Non-modal, auto-hiding (5 s) notice "‹name› connected" / "‹name› disconnected" (remote-control §3.8); never takes
 * focus. Only approved devices produce notices.
 */
@Composable
public fun RemoteConnectionNotice(remote: RemoteControl, modifier: Modifier = Modifier) {
    val tracker = remember { NoticeTracker() }
    var notice by remember { mutableStateOf<ConnectionNotice?>(null) }
    LaunchedEffect(remote) {
        combine(remote.state, remote.pairingRequests) { state, requests ->
            tracker.update(state, requests.map { it.device.id }.toSet())
        }.collect { notices -> notices.lastOrNull()?.let { notice = it } }
    }
    val current = notice ?: return
    LaunchedEffect(current) {
        delay(NoticeDuration)
        if (notice == current) notice = null
    }
    val name = current.device.displayName()
    TelvyText(
        stringResource(
            if (current.connected) Res.string.remote_notice_connected else Res.string.remote_notice_disconnected,
            name,
        ),
        style = TelvyTheme.typography.bodyLarge,
        color = TelvyTheme.colors.onSurface,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .focusProperties { canFocus = false }
            .background(TelvyTheme.colors.surfaceVariant, TelvyTheme.shapes.medium)
            .padding(horizontal = TelvyTheme.spacing.m, vertical = TelvyTheme.spacing.s)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(RemoteTags.NOTICE),
    )
}
