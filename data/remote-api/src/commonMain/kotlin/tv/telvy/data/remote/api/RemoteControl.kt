package tv.telvy.data.remote.api

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlin.jvm.JvmInline
import kotlin.time.Instant

/** Process-wide singleton. Starts/stops itself from settings + foreground state (§3.5); never throws to callers. */
public interface RemoteControl {
    public val state: StateFlow<RemoteControlState>

    /** Pending approvals, oldest first, at most [MAX_PENDING_REQUESTS]. Shown by the pairing prompt (§3.8). */
    public val pairingRequests: StateFlow<List<PairingRequest>>

    /** Approve: the device is stored in the approved list (SecureStorage) and commands are unblocked (§3.4). */
    public suspend fun approve(requestId: PairingRequestId): RemoteResult

    /**
     * Deny (§3.4 rule P8): the device ID is added to the persistent denied list, and the screen identity is rotated
     * (new screen ID, lounge token and lounge device ID; approved list, registration counter and taint cleared), which
     * disconnects every remote. Approved phones have to link again.
     */
    public suspend fun deny(requestId: PairingRequestId): RemoteResult

    /** Back / 60 s timeout on the prompt (§3.4 rule P9): commands stay blocked while the device is connected. */
    public suspend fun dismiss(requestId: PairingRequestId): RemoteResult

    /** Fetches a fresh "Link with TV code" while the caller collects; completes when the collector cancels. */
    public fun linkCodes(): Flow<LinkCodeState>

    public suspend fun forgetDevice(id: RemoteDeviceId): RemoteResult

    /** Deletes all pairing data (incl. the denied list) from SecureStorage; a new screen identity on next start. */
    public suspend fun resetPairing(): RemoteResult

    public companion object {
        public const val MAX_PENDING_REQUESTS: Int = 3
        public const val MAX_APPROVED_DEVICES: Int = 16
    }
}

public sealed interface RemoteControlState {
    /** Setting off (default). */
    public data object Disabled : RemoteControlState

    public data class Unavailable(val reason: UnavailableReason) : RemoteControlState

    /** Enabled, app in background (§3.5). */
    public data object Paused : RemoteControlState

    public data object Starting : RemoteControlState

    public data class Running(
        val lounge: LoungeStatus,
        val discovery: DiscoveryStatus,
        /** Devices currently in the lounge. */
        val connected: List<RemoteDevice>,
        /** Persisted approvals. */
        val approved: List<RemoteDevice>,
        /** True while any connected device is not approved (§3.4). */
        val commandsBlocked: Boolean,
        /** An unapproved device joined this screen identity (§3.4 P4). */
        val tainted: Boolean,
    ) : RemoteControlState
}

public enum class UnavailableReason { NotAReceiver, SecureStorageUnavailable }

public enum class LoungeStatus { Connecting, Connected, Reconnecting, Offline }

public enum class DiscoveryStatus { Off, UnsupportedPlatform, NoLanInterface, Advertising, Error }

public data class RemoteDevice(
    val id: RemoteDeviceId,
    /** Sanitized display name (§3.3 rule V9); untrusted, shown as text only. */
    val name: String,
    val kind: RemoteDeviceKind,
) {
    /** No id/name in logs. */
    override fun toString(): String = "RemoteDevice(kind=$kind)"
}

@JvmInline
public value class RemoteDeviceId(public val value: String) {
    override fun toString(): String = "RemoteDeviceId(***)"
}

public enum class RemoteDeviceKind { Phone, Tablet, Desktop, Unknown }

public data class PairingRequest(
    val id: PairingRequestId,
    val device: RemoteDevice,
    val via: PairingVia,
    /** The joining device uses an ID from the approved list; the prompt shows a spoofing warning (§3.8). */
    val claimsApprovedId: Boolean,
)

@JvmInline
public value class PairingRequestId(public val value: String)

public enum class PairingVia { Discovery, LinkCode, Unknown }

public sealed interface LinkCodeState {
    public data object Loading : LinkCodeState

    /** 12 digits, displayed grouped "123 456 789 012"; refreshed before [expiresAt]. */
    public data class Code(val digits: String, val expiresAt: Instant) : LinkCodeState {
        override fun toString(): String = "Code(***)"
    }

    public data class Failed(val error: RemoteError) : LinkCodeState
}

public sealed interface RemoteResult {
    public data object Ok : RemoteResult

    public data class Failed(val error: RemoteError) : RemoteResult
}

public enum class RemoteError { Network, SecureStorageUnavailable, NotRunning, NotFound, RateLimited, Protocol }
