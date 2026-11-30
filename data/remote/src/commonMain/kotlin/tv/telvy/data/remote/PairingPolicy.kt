package tv.telvy.data.remote

import kotlinx.serialization.Serializable
import tv.telvy.data.remote.api.PairingRequest
import tv.telvy.data.remote.api.PairingRequestId
import tv.telvy.data.remote.api.PairingVia
import tv.telvy.data.remote.api.RemoteControl
import tv.telvy.data.remote.api.RemoteDevice
import tv.telvy.data.remote.api.RemoteDeviceId
import tv.telvy.data.remote.api.RemoteDeviceKind
import kotlin.time.Clock
import kotlin.time.Instant

@Serializable
internal data class ApprovedEntry(val id: String, val name: String, val kind: RemoteDeviceKind, val approvedAt: Long) {
    fun toDevice(): RemoteDevice = RemoteDevice(RemoteDeviceId(id), name, kind)

    override fun toString(): String = "ApprovedEntry(kind=$kind)"
}

/** Persistent per-identity pairing state (`remote.approved_devices`, §3.4). */
@Serializable
internal data class PairingState(
    val approved: List<ApprovedEntry> = emptyList(),
    val pendingRegistrations: Int = 0,
    val tainted: Boolean = false,
) {
    override fun toString(): String =
        "PairingState(approved=${approved.size}, pending=$pendingRegistrations, tainted=$tainted)"

    companion object {
        const val MAX_PENDING_REGISTRATIONS: Int = 20
    }
}

/** How a device currently in the lounge is treated (§3.4 P3–P9). Only [Silent] and [Allowed] do not block. */
internal enum class MemberStatus { Silent, Allowed, Pending, Dismissed, Denied, Unprompted }

internal class Member(val key: String, val device: RemoteDevice?, var status: MemberStatus, var requestId: String?)

/** What a policy call changed; the caller persists [persist] before it publishes [requestsChanged] (P2, P4). */
internal data class PolicyEffect(val persist: Boolean = false, val requestsChanged: Boolean = false)

/**
 * The §3.4 pairing policy (P1–P11) as a pure state machine. Not thread-safe: [DefaultRemoteControl] serializes
 * every call. Never logs.
 */
@Suppress("TooManyFunctions", "ReturnCount")
internal class PairingPolicy(
    initial: PairingState,
    denied: List<String>,
    private val clock: Clock,
    private val newRequestId: () -> String,
) {
    var state: PairingState = initial
        private set
    var denied: List<String> = denied
        private set

    private val members = LinkedHashMap<String, Member>()
    private val lastPrompt = HashMap<String, Instant>()
    private var overflow = false
    private var lastVia: PairingVia = PairingVia.Unknown

    val connected: List<RemoteDevice> get() = members.values.mapNotNull { it.device }

    val requests: List<PairingRequest>
        get() = members.values.filter { it.status == MemberStatus.Pending }.mapNotNull { m ->
            val device = m.device ?: return@mapNotNull null
            PairingRequest(
                id = PairingRequestId(m.requestId ?: return@mapNotNull null),
                device = device,
                via = requestVia[m.key] ?: PairingVia.Unknown,
                claimsApprovedId = isApproved(m.key),
            )
        }

    private val requestVia = HashMap<String, PairingVia>()

    /** P6. */
    val commandsBlocked: Boolean
        get() = overflow || members.values.any { it.status != MemberStatus.Silent && it.status != MemberStatus.Allowed }

    fun isApproved(id: String): Boolean = state.approved.any { it.id == id }

    /** P2: a pairing registration succeeded (DIAL launch or a new link-code display session). */
    fun registrationIssued(via: PairingVia): PolicyEffect {
        lastVia = via
        val next = (state.pendingRegistrations + 1).coerceAtMost(PairingState.MAX_PENDING_REGISTRATIONS)
        if (next == state.pendingRegistrations) return PolicyEffect()
        state = state.copy(pendingRegistrations = next)
        return PolicyEffect(persist = true)
    }

    /** P1 delta: `remoteConnected`. A join of an ID already present is evaluated again (it may be a second device). */
    fun onJoin(device: LoungeDevice): PolicyEffect {
        val existing = members[device.rawKey]
        if (existing != null && existing.status in Sticky) return PolicyEffect()
        if (existing == null && members.size >= LoungeCommands.MAX_TRACKED_DEVICES) {
            overflow = true
            return PolicyEffect()
        }
        return evaluate(device)
    }

    fun onLeave(rawKey: String): PolicyEffect {
        val removed = members.remove(rawKey) ?: return PolicyEffect()
        requestVia.remove(rawKey)
        if (members.size < LoungeCommands.MAX_TRACKED_DEVICES) overflow = false
        return PolicyEffect(requestsChanged = removed.status == MemberStatus.Pending)
    }

    /** P1: `loungeStatus` is authoritative. */
    fun onStatus(devices: List<LoungeDevice>): PolicyEffect {
        val keys = devices.map { it.rawKey }.toSet()
        var effect = PolicyEffect()
        members.keys.filter { it !in keys }.forEach { effect = effect + onLeave(it) }
        overflow = keys.size > LoungeCommands.MAX_TRACKED_DEVICES
        devices.distinctBy { it.rawKey }.filter { it.rawKey !in members }.forEach { effect = effect + onJoin(it) }
        return effect
    }

    private fun evaluate(device: LoungeDevice): PolicyEffect {
        val id = device.id
        val remote = id?.let { RemoteDevice(RemoteDeviceId(it), device.name, device.kind) }
        val member = Member(device.rawKey, remote, MemberStatus.Unprompted, null)
        members[device.rawKey] = member
        return when {
            // V8: without a valid ID the device can never be approved; it just blocks.
            id == null -> PolicyEffect()
            id in denied -> {
                member.status = MemberStatus.Denied
                PolicyEffect()
            }
            isApproved(id) && silentAllowed(except = device.rawKey) -> {
                member.status = MemberStatus.Silent
                PolicyEffect()
            }
            else -> prompt(member, taint = !isApproved(id))
        }
    }

    /** P3. */
    private fun silentAllowed(except: String): Boolean = state.pendingRegistrations == 0 && !state.tainted &&
        members.values.none { it.key != except && it.status !in Unblocking }

    /** P4 (taint) and the §3.3 prompt limits. */
    private fun prompt(member: Member, taint: Boolean): PolicyEffect {
        val persist = taint && !state.tainted
        if (persist) state = state.copy(tainted = true)
        val now = clock.now()
        val last = lastPrompt[member.key]
        val pending = members.values.count { it.status == MemberStatus.Pending }
        val recentlyPrompted = last != null && now - last < RemoteLimits.PROMPT_INTERVAL
        if (recentlyPrompted || pending >= RemoteControl.MAX_PENDING_REQUESTS) {
            return PolicyEffect(persist = persist)
        }
        lastPrompt[member.key] = now
        member.status = MemberStatus.Pending
        member.requestId = newRequestId()
        requestVia[member.key] = if (state.pendingRegistrations > 0) lastVia else PairingVia.Unknown
        return PolicyEffect(persist = persist, requestsChanged = true)
    }

    private fun pendingMember(requestId: PairingRequestId): Member? =
        members.values.firstOrNull { it.status == MemberStatus.Pending && it.requestId == requestId.value }

    /** P7. Returns null when the request is unknown. */
    fun approve(requestId: PairingRequestId): PolicyEffect? {
        val member = pendingMember(requestId) ?: return null
        val device = member.device ?: return null
        val entry = ApprovedEntry(device.id.value, device.name, device.kind, clock.now().toEpochMilliseconds())
        val approved = (state.approved.filter { it.id != entry.id } + entry)
            .takeLast(RemoteControl.MAX_APPROVED_DEVICES)
        val pending = (state.pendingRegistrations - 1).coerceAtLeast(0)
        state = state.copy(approved = approved, pendingRegistrations = pending)
        member.status = MemberStatus.Allowed
        member.requestId = null
        return PolicyEffect(persist = true, requestsChanged = true)
    }

    /** P9. */
    fun dismiss(requestId: PairingRequestId): PolicyEffect? {
        val member = pendingMember(requestId) ?: return null
        member.status = MemberStatus.Dismissed
        member.requestId = null
        return PolicyEffect(requestsChanged = true)
    }

    /** P8 first half: the ID joins the denied list. The caller then rotates the identity ([rotate]). */
    fun deny(requestId: PairingRequestId): String? {
        val member = pendingMember(requestId) ?: return null
        val id = member.device?.id?.value ?: return null
        denied = (denied.filter { it != id } + id).takeLast(MAX_DENIED)
        member.status = MemberStatus.Denied
        member.requestId = null
        return id
    }

    /** P8/P10 second half: a new identity starts empty; every remote is out of the lounge. */
    fun rotate(clearDenied: Boolean) {
        state = PairingState()
        if (clearDenied) denied = emptyList()
        members.clear()
        requestVia.clear()
        overflow = false
    }

    /** Settings "Forget": the device leaves the approved list; if it is connected it now blocks (no silent rejoin). */
    fun forget(id: String): Boolean {
        if (!isApproved(id)) return false
        state = state.copy(approved = state.approved.filter { it.id != id })
        members[id]?.takeIf { it.status in Unblocking }?.status = MemberStatus.Unprompted
        return true
    }

    /** Drops older entries until [fits] accepts the state (the ≤ 4 KiB storage limit, AC-33). */
    fun trimApproved(fits: (PairingState) -> Boolean) {
        while (!fits(state) && state.approved.isNotEmpty()) state = state.copy(approved = state.approved.drop(1))
    }

    fun trimDenied(fits: (List<String>) -> Boolean) {
        while (!fits(denied) && denied.isNotEmpty()) denied = denied.drop(1)
    }

    private operator fun PolicyEffect.plus(other: PolicyEffect) =
        PolicyEffect(persist || other.persist, requestsChanged || other.requestsChanged)

    companion object {
        const val MAX_DENIED: Int = 32
        private val Unblocking = setOf(MemberStatus.Silent, MemberStatus.Allowed)
        private val Sticky = setOf(MemberStatus.Pending, MemberStatus.Denied)
    }
}
