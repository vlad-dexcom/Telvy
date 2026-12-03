package tv.telvy.feature.remote.sender

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.DiscoveredScreen
import tv.telvy.data.remote.api.sender.DiscoveryState
import tv.telvy.data.remote.api.sender.RemoteSender
import tv.telvy.data.remote.api.sender.SavedScreen
import tv.telvy.data.remote.api.sender.SavedScreenId
import tv.telvy.data.remote.api.sender.SenderError
import tv.telvy.data.remote.api.sender.SenderResult
import tv.telvy.data.remote.api.sender.SenderState

/** Where a connection started on the Connect screen is (remote-sender §3.7). */
public sealed interface ConnectPhase {
    /** No attempt from this screen: the lists and the code field are shown. */
    public data object Browsing : ConnectPhase

    /** Pairing and binding; [name] is the TV's sanitized name once known. */
    public data class Connecting(val name: String?) : ConnectPhase

    /** Bound, waiting for Allow on the TV ("Allow ‹phone› on the TV"). */
    public data class Waiting(val name: String) : ConnectPhase

    /** No state from the TV for 60 s: message with Try again / Cancel. */
    public data class NoResponse(val name: String) : ConnectPhase

    /** The TV allowed the phone (`approval == Active`): the screen calls `onConnected`. */
    public data object Connected : ConnectPhase
}

/** State of the Connect to TV screen. */
public data class SenderConnectUiState(
    /** Remembered TVs, most recent first. */
    val saved: List<SavedScreen>,
    /** Null until the screen starts a search. */
    val discovery: DiscoveryState?,
    /** The digits typed or pasted (at most 12). */
    val code: String,
    /** The last failure of an attempt from this screen ([SenderError.InvalidCode] is shown inline). */
    val error: SenderError?,
    /** "Remember this TV" (on by default). */
    val remember: Boolean,
    /** False when SecureStorage is unavailable: the switch is disabled and every connection is session-only. */
    val canRemember: Boolean,
    val phase: ConnectPhase,
    /** The name the TV prompt shows for this phone ("Telvy (Android)", remote-sender §3.3). */
    val phoneName: String,
) {
    /** Connect for the code is enabled with exactly 12 digits. */
    val codeComplete: Boolean get() = code.length == CodeLength
}

private const val CodeLength = 12

/**
 * The Connect to TV screen (remote-sender §3.7): saved TVs, Wi-Fi discovery while the screen is shown, code entry,
 * "Remember this TV" and the waiting state after pairing. It never approves anything: the TV's prompt decides
 * (§3.3); "Try again" repeats the user's last attempt, so the TV prompts again.
 */
@Suppress("TooManyFunctions") // The screen's user actions (§3.7).
public class SenderConnectViewModel(
    private val sender: RemoteSender,
    phoneName: String,
) : ViewModel() {
    private class Local(
        val code: String = "",
        val error: SenderError? = null,
        val remember: Boolean = true,
        val discovery: DiscoveryState? = null,
        /** An attempt from this screen is running or bound. */
        val attempting: Boolean = false,
        /** The attempt's connect call returned Ok (the bind session is open). */
        val bound: Boolean = false,
    )

    private val local = MutableStateFlow(Local())
    private var discoveryJob: Job? = null
    private var attemptJob: Job? = null
    private var lastAttempt: (suspend (Boolean) -> SenderResult)? = null

    public val state: StateFlow<SenderConnectUiState> = combine(
        sender.savedScreens,
        sender.canRemember,
        sender.state,
        local,
    ) { saved, canRemember, senderState, l ->
        SenderConnectUiState(
            saved = saved,
            discovery = l.discovery,
            code = l.code,
            error = l.error,
            remember = l.remember && canRemember,
            canRemember = canRemember,
            phase = phase(l, senderState),
            phoneName = phoneName,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        SenderConnectUiState(
            saved = sender.savedScreens.value,
            discovery = null,
            code = "",
            error = null,
            remember = sender.canRemember.value,
            canRemember = sender.canRemember.value,
            phase = ConnectPhase.Browsing,
            phoneName = phoneName,
        ),
    )

    @Suppress("ReturnCount")
    private fun phase(l: Local, s: SenderState): ConnectPhase {
        if (!l.attempting) return ConnectPhase.Browsing
        if (!l.bound) return ConnectPhase.Connecting((s as? SenderState.Connecting)?.screen?.name)
        return when (s) {
            is SenderState.Connected -> when (s.approval) {
                ApprovalState.Active -> ConnectPhase.Connected
                ApprovalState.WaitingForTv -> ConnectPhase.Waiting(s.screen.name)
                ApprovalState.NoResponse -> ConnectPhase.NoResponse(s.screen.name)
            }
            is SenderState.Connecting -> ConnectPhase.Connecting(s.screen.name)
            is SenderState.Reconnecting -> ConnectPhase.Connecting(s.screen.name)
            else -> ConnectPhase.Browsing
        }
    }

    /** Starts the Wi-Fi search; the screen calls it when shown and [stopDiscovery] when left (§3.4). */
    public fun startDiscovery() {
        if (discoveryJob?.isActive == true) return
        discoveryJob = viewModelScope.launch {
            local.update { Local(it.code, it.error, it.remember, DiscoveryState.Searching, it.attempting, it.bound) }
            sender.discover().collect { d ->
                local.update { Local(it.code, it.error, it.remember, d, it.attempting, it.bound) }
            }
        }
    }

    public fun stopDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = null
    }

    /** "Search again" after a finished search. */
    public fun searchAgain() {
        stopDiscovery()
        startDiscovery()
    }

    /** Keeps only the digits of [text] (paste with spaces accepted), at most 12; clears an inline error. */
    public fun setCode(text: String) {
        val digits = text.filter { it in '0'..'9' }.take(CodeLength)
        local.update { Local(digits, null, it.remember, it.discovery, it.attempting, it.bound) }
    }

    public fun setRemember(remember: Boolean) {
        local.update { Local(it.code, it.error, remember, it.discovery, it.attempting, it.bound) }
    }

    public fun connectWithCode() {
        val code = local.value.code
        attempt { remember -> sender.connectWithCode(code, remember) }
    }

    public fun connect(screen: DiscoveredScreen) {
        attempt { remember -> sender.connect(screen, remember) }
    }

    public fun connect(screen: SavedScreenId) {
        attempt { _ -> sender.connect(screen) }
    }

    /** "Forget" on a saved TV. */
    public fun forget(screen: SavedScreenId) {
        viewModelScope.launch { sender.forget(screen) }
    }

    /** "Try again" after the TV did not respond: ends the session and repeats the user's last attempt. */
    public fun tryAgain() {
        val last = lastAttempt ?: return
        viewModelScope.launch {
            sender.disconnect()
            attempt(last)
        }
    }

    /** Cancel while connecting or waiting: ends the attempt and the bind session (the TV stays remembered). */
    public fun cancel() {
        attemptJob?.cancel()
        val bound = local.value.bound
        local.update { Local(it.code, null, it.remember, it.discovery, attempting = false, bound = false) }
        if (bound || sender.state.value !is SenderState.Idle) viewModelScope.launch { sender.disconnect() }
    }

    /** The screen consumed [ConnectPhase.Connected]. */
    public fun onConnectedHandled() {
        local.update { Local(it.code, null, it.remember, it.discovery, attempting = false, bound = false) }
    }

    private fun attempt(block: suspend (Boolean) -> SenderResult) {
        if (attemptJob?.isActive == true) return
        lastAttempt = block
        val remember = local.value.remember && sender.canRemember.value
        local.update { Local(it.code, null, it.remember, it.discovery, attempting = true, bound = false) }
        attemptJob = viewModelScope.launch {
            when (val result = block(remember)) {
                SenderResult.Ok -> local.update {
                    Local(it.code, null, it.remember, it.discovery, attempting = true, bound = true)
                }
                is SenderResult.Failed -> local.update {
                    Local(it.code, result.error, it.remember, it.discovery, attempting = false, bound = false)
                }
            }
        }
    }

    override fun onCleared() {
        // §3.3 "One active TV": discovery and attempts end with the screen; a bound connection stays.
        stopDiscovery()
        attemptJob?.cancel()
    }
}
