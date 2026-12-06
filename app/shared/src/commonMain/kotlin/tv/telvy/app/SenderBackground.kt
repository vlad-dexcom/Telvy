package tv.telvy.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import tv.telvy.core.model.Thumbnail
import tv.telvy.data.remote.api.AppVisibility
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.RemoteSender
import tv.telvy.data.remote.api.sender.SenderCommand
import tv.telvy.data.remote.api.sender.SenderKeepAlive
import tv.telvy.data.remote.api.sender.SenderState
import tv.telvy.data.remote.api.sender.TvPlayState
import tv.telvy.data.remote.api.sender.TvPlayback
import tv.telvy.feature.remote.sender.SenderVideo
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** remote-sender §3.13 (PR-S3): whether `RemoteSenderService` runs. Set only by the service (Android). */
public class SenderServiceState {
    private val mutableRunning = MutableStateFlow(false)
    public val running: StateFlow<Boolean> = mutableRunning.asStateFlow()

    public fun set(running: Boolean) {
        mutableRunning.value = running
    }
}

/** §3.3 Lifecycle (PR-S3): the bind session runs while a Telvy activity is started **or** the service runs. */
internal class ServiceAwareKeepAlive(
    visibility: AppVisibility,
    service: SenderServiceState,
    scope: CoroutineScope,
) : SenderKeepAlive {
    override val active: StateFlow<Boolean> = combine(visibility.isForeground, service.running) { a, b -> a || b }
        .stateIn(scope, SharingStarted.Eagerly, visibility.isForeground.value || service.running.value)
}

/** The sender is `Connected`, the TV allowed the phone and is online: the controls are enabled (§3.13). */
internal val SenderState.controlsEnabled: Boolean
    get() = this is SenderState.Connected && approval == ApprovalState.Active && screenOnline

/**
 * Actions of the background notification and the session (§3.13): there is no connect, pair, approve or forget
 * action. [Play]/[Pause] come from the session, [Toggle] from the notification.
 */
public enum class SenderAction { SeekBack, Toggle, Play, Pause, SeekForward, Disconnect }

/**
 * Notification and MediaSession commands (§3.13, AC-S58/AC-S63): every one goes through [RemoteSender]
 * (`sendFromBackground`: allow-list, `Active` gating, rate limits, reconnect when the channel is not bound).
 */
public suspend fun RemoteSender.perform(action: SenderAction) {
    val command = when (action) {
        SenderAction.Disconnect -> return disconnect()
        SenderAction.SeekBack -> SenderCommand.SeekBy(-SenderSeekStep)
        SenderAction.SeekForward -> SenderCommand.SeekBy(SenderSeekStep)
        SenderAction.Play -> SenderCommand.Play
        SenderAction.Pause -> SenderCommand.Pause
        SenderAction.Toggle -> {
            val playing = (state.value as? SenderState.Connected)?.playback?.state == TvPlayState.Playing
            if (playing) SenderCommand.Pause else SenderCommand.Play
        }
    }
    sendFromBackground(command)
}

/** ±10 s, the step of the remote screen and the player (§3.7). */
public val SenderSeekStep: Duration = 10.seconds

/** What the notification and the session show (§3.13); only what the remote screen shows, never an identifier. */
public data class SenderNotificationContent(
    /** The looked-up title, null when nothing plays (then [text] is "Connected to ‹TV›"). */
    val title: String?,
    val channel: String?,
    val text: SenderNotificationText,
    /** The sanitized TV name the user saw when connecting. */
    val tvName: String,
    val playback: TvPlayback?,
    val controlsEnabled: Boolean,
    val thumbnails: List<Thumbnail>,
) {
    val playing: Boolean get() = playback?.state == TvPlayState.Playing
}

public enum class SenderNotificationText { OnTv, Connected, Reconnecting }

/**
 * The notification content for [state] with the shared lookup's [known] videos; null when the service has nothing to
 * show (not connected). A failed or pending lookup shows [videoOnTv] as the title, like the remote screen.
 */
public fun senderNotificationContent(
    state: SenderState,
    known: Map<tv.telvy.core.model.VideoId, SenderVideo>,
    videoOnTv: String,
): SenderNotificationContent? {
    val (screen, connected) = when (state) {
        is SenderState.Connected -> state.screen to state
        is SenderState.Reconnecting -> state.screen to null
        else -> return null
    }
    val playback = connected?.playback
    val video = playback?.videoId?.let { known[it] }
    val nothing = playback?.videoId == null || playback.state == TvPlayState.Idle
    val text = when {
        connected == null -> SenderNotificationText.Reconnecting
        nothing -> SenderNotificationText.Connected
        else -> SenderNotificationText.OnTv
    }
    return SenderNotificationContent(
        title = if (nothing) null else video?.title ?: videoOnTv,
        channel = if (nothing) null else video?.channel,
        text = text,
        tvName = screen.name,
        playback = playback,
        controlsEnabled = state.controlsEnabled,
        thumbnails = if (nothing) emptyList() else video?.thumbnails.orEmpty(),
    )
}

/** Why the service stops itself (§3.13 Stop). */
public enum class SenderStopReason { NotConnected, Inactive, Unreachable }

private enum class ServiceActivity { Ended, Playing, Inactive, Unreachable }

private fun SenderState.activity(): ServiceActivity = when (this) {
    is SenderState.Connected -> when {
        !screenOnline -> ServiceActivity.Unreachable
        approval == ApprovalState.Active &&
            (playback?.state == TvPlayState.Playing || playback?.state == TvPlayState.Buffering) ->
            ServiceActivity.Playing
        else -> ServiceActivity.Inactive
    }
    is SenderState.Reconnecting -> ServiceActivity.Unreachable
    // Idle, Lost, Unavailable, and Connecting (another TV: the new connection starts the service again).
    else -> ServiceActivity.Ended
}

/**
 * §3.13 Stop: returns when the service must stop. Not connected (Disconnect, forget, another TV, `Idle`, `Lost`,
 * `Unavailable`) → at once. While no Telvy activity is started ([activityStarted] false): the TV has not been
 * `Playing`/`Buffering` (reports `Idle`, `Ended`, `Unstarted`, `Paused`, no state, or the connection is down) for
 * [InactiveLimit], or the sender has been `Reconnecting`/`!screenOnline` without a break for [UnreachableLimit]. The
 * two timers are independent, so a connection that flaps between reconnecting and waiting for the TV still ends
 * after [InactiveLimit]. A started activity restarts both.
 */
@OptIn(ExperimentalCoroutinesApi::class)
public suspend fun awaitSenderServiceStop(
    state: Flow<SenderState>,
    activityStarted: Flow<Boolean>,
): SenderStopReason {
    val cases = combine(state.map { it.activity() }, activityStarted) { a, s -> a to s }.distinctUntilChanged()
    val ended = cases.filter { (activity, _) -> activity == ServiceActivity.Ended }
        .map { SenderStopReason.NotConnected }
    val inactive = cases.map { (activity, started) -> !started && activity != ServiceActivity.Playing }
        .timer(InactiveLimit, SenderStopReason.Inactive)
    val unreachable = cases.map { (activity, started) -> !started && activity == ServiceActivity.Unreachable }
        .timer(UnreachableLimit, SenderStopReason.Unreachable)
    return merge(ended, inactive, unreachable).first()
}

/** Emits [reason] once this flow has been true for [limit] without a break. */
@OptIn(ExperimentalCoroutinesApi::class)
private fun Flow<Boolean>.timer(limit: Duration, reason: SenderStopReason): Flow<SenderStopReason> =
    distinctUntilChanged().transformLatest { running ->
        if (running) {
            delay(limit)
            emit(reason)
        }
    }

public val InactiveLimit: Duration = 10.minutes
public val UnreachableLimit: Duration = 5.minutes

/**
 * §3.13 Start: true exactly while the service should be asked to start — the sender is `Connected(Active)` and a
 * Telvy activity is started (a foreground start), and the service does not run yet.
 */
internal fun senderServiceWanted(
    state: Flow<SenderState>,
    activityStarted: Flow<Boolean>,
    running: Flow<Boolean>,
): Flow<Boolean> = combine(
    state.map { it is SenderState.Connected && it.approval == ApprovalState.Active },
    activityStarted,
    running,
) { active, started, isRunning -> active && started && !isRunning }.distinctUntilChanged()

/**
 * §3.13 notification permission (Android 13+): asked once, at the first `Active` connection, after a one-line
 * rationale. Bound only on Android phones.
 */
internal interface NotificationPermissionGate {
    /** API 33+, not granted and never asked. */
    fun shouldAsk(): Boolean

    /** Asked before and not granted: "Linked TVs" shows how to enable it. */
    fun denied(): Boolean

    /** The user continued from the rationale: marks it asked and shows the system dialog. */
    suspend fun request()

    /** The user dismissed the rationale: marks it asked; no system dialog, no further prompts. */
    fun decline()
}

/**
 * §3.13 content intent: `MainActivity` received `OPEN_TV_REMOTE` (no data, no extras). The app opens
 * `RemoteSenderControlRoute` only while the sender is `Connected`.
 */
public class SenderOpenRequests {
    private val mutablePending = MutableStateFlow(0)
    private var consumed = 0
    public val pending: StateFlow<Int> = mutablePending.asStateFlow()

    public fun post() {
        mutablePending.value++
    }

    /** True once per posted request (a re-created window does not open the remote again). */
    internal fun take(): Boolean {
        val posted = mutablePending.value
        if (posted <= consumed) return false
        consumed = posted
        return true
    }
}
