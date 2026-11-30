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

/** One sender ID in the lounge; [sessions] counts its joins, so one leave cannot hide a second session (P1). */
internal class Member(val key: String, val device: RemoteDevice?, var status: MemberStatus, var requestId: String?) {
    var sessions: Int = 1
}

/**
 * What a policy call changed; the caller persists [persist] before it publishes [requestsChanged] (P2, P4). [rebind]:
 * an unattributed message suggests a member left; only a new bind session's status may remove it (P1).
 */
internal data class PolicyEffect(
    val persist: Boolean = false,
    val requestsChanged: Boolean = false,
    val rebind: Boolean = false,
)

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

    // A join beyond MAX_MEMBERS that could not be tracked; blocks until an authoritative loungeStatus (V10).
    private var untracked = false
    private var lastVia: PairingVia = PairingVia.Unknown

    // A new bind session knows nobody until its bind-open loungeStatus: commands stay blocked until then (P1, P6).
    var awaitingStatus: Boolean = true
        private set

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
        get() = awaitingStatus || untracked || members.size > LoungeCommands.MAX_TRACKED_DEVICES ||
            members.values.any { it.status != MemberStatus.Silent && it.status != MemberStatus.Allowed }

    fun isApproved(id: String): Boolean = state.approved.any { it.id == id }

    /** P2: a pairing registration succeeded (DIAL launch or a new link-code display session). */
    fun registrationIssued(via: PairingVia): PolicyEffect {
        lastVia = via
        val next = (state.pendingRegistrations + 1).coerceAtMost(PairingState.MAX_PENDING_REGISTRATIONS)
        if (next == state.pendingRegistrations) return PolicyEffect()
        state = state.copy(pendingRegistrations = next)
        return PolicyEffect(persist = true)
    }

    /** A new bind session opened: blocked until its first valid `loungeStatus`. */
    fun sessionStarted() {
        awaitingStatus = true
    }

    /** Everything the policy holds, so a change can be rolled back when persisting it fails. */
    class Snapshot internal constructor(internal val restore: () -> Unit)

    fun snapshot(): Snapshot {
        val savedState = state
        val savedDenied = denied
        val savedMembers = members.values.map { m ->
            Member(m.key, m.device, m.status, m.requestId).also { it.sessions = m.sessions }
        }
        val savedPrompts = HashMap(lastPrompt)
        val savedVia = HashMap(requestVia)
        val savedUntracked = untracked
        val savedLastVia = lastVia
        val savedAwaiting = awaitingStatus
        return Snapshot {
            state = savedState
            denied = savedDenied
            members.clear()
            savedMembers.forEach { members[it.key] = it }
            lastPrompt.clear()
            lastPrompt.putAll(savedPrompts)
            requestVia.clear()
            requestVia.putAll(savedVia)
            untracked = savedUntracked
            lastVia = savedLastVia
            awaitingStatus = savedAwaiting
        }
    }

    fun restore(snapshot: Snapshot) {
        snapshot.restore()
    }

    /** A DIAL registration counted by [registrationIssued] failed upstream: take the increment back. */
    fun registrationFailed(): PolicyEffect {
        if (state.pendingRegistrations == 0) return PolicyEffect()
        state = state.copy(pendingRegistrations = state.pendingRegistrations - 1)
        return PolicyEffect(persist = true)
    }

    /** P1 delta: `remoteConnected`. A join of an ID already present is evaluated again (it may be a second device). */
    fun onJoin(device: LoungeDevice): PolicyEffect {
        val existing = members[device.rawKey]
        if (existing != null) {
            existing.sessions++
            if (existing.status in Sticky) return PolicyEffect()
        } else if (members.size >= MAX_MEMBERS) {
            untracked = true
            return PolicyEffect()
        }
        return evaluate(device, sessions = existing?.sessions ?: 1)
    }

    /**
     * P1: `remoteDisconnected` is unattributed (a sender can relay it, PR-R2 recordings), so it removes nobody; it
     * only asks for a new bind session, whose open response lists the members.
     */
    fun onLeave(): PolicyEffect =
        PolicyEffect(rebind = members.isNotEmpty() || untracked)

    /** Ends one session of the key; the member goes only when its last session left. */
    private fun removeSession(rawKey: String): PolicyEffect {
        val member = members[rawKey] ?: return PolicyEffect()
        if (--member.sessions > 0) return PolicyEffect()
        members.remove(rawKey)
        requestVia.remove(rawKey)
        return PolicyEffect(requestsChanged = member.status == MemberStatus.Pending)
    }

    /**
     * P1: only the `loungeStatus` of a bind-open response ([authoritative]) is the member list (members, their
     * session counts, and the V10 overflow). Any other `loungeStatus` may have been relayed by a sender: it only adds
     * members, and asks for a re-bind when it suggests that a member left.
     */
    fun onStatus(devices: List<LoungeDevice>, authoritative: Boolean): PolicyEffect {
        if (!authoritative) return onUnattributedStatus(devices)
        awaitingStatus = false
        val counts = devices.groupingBy { it.rawKey }.eachCount()
        var effect = PolicyEffect()
        members.values.filter { it.key !in counts }.forEach {
            it.sessions = 1
            effect = effect + removeSession(it.key)
        }
        members.values.forEach { it.sessions = counts.getValue(it.key) }
        untracked = counts.size > MAX_MEMBERS
        devices.distinctBy { it.rawKey }.filter { it.rawKey !in members }.forEach { device ->
            effect = effect + onJoin(device)
            members[device.rawKey]?.sessions = counts.getValue(device.rawKey)
        }
        return effect
    }

    private fun onUnattributedStatus(devices: List<LoungeDevice>): PolicyEffect {
        val counts = devices.groupingBy { it.rawKey }.eachCount()
        var effect = PolicyEffect(rebind = members.values.any { (counts[it.key] ?: 0) < it.sessions })
        members.values.forEach { m -> counts[m.key]?.let { m.sessions = maxOf(m.sessions, it) } }
        if (counts.size > MAX_MEMBERS) untracked = true
        devices.distinctBy { it.rawKey }.filter { it.rawKey !in members }.forEach { device ->
            effect = effect + onJoin(device)
            members[device.rawKey]?.sessions = counts.getValue(device.rawKey)
        }
        return effect
    }

    private fun evaluate(device: LoungeDevice, sessions: Int): PolicyEffect {
        val id = device.id
        val remote = id?.let { RemoteDevice(RemoteDeviceId(it), device.name, device.kind) }
        val member = Member(device.rawKey, remote, MemberStatus.Unprompted, null).also { it.sessions = sessions }
        members[device.rawKey] = member
        return when {
            // V8: without a valid ID the device can never be approved; it blocks and, being unknown, taints (P4).
            id == null -> taint()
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

    private fun taint(): PolicyEffect {
        if (state.tainted) return PolicyEffect()
        state = state.copy(tainted = true)
        return PolicyEffect(persist = true)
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
        // P7 (decision 15): approving while no other unapproved device is in the lounge clears the taint.
        val othersBlocking = untracked || awaitingStatus || members.size > LoungeCommands.MAX_TRACKED_DEVICES ||
            members.values.any { it !== member && it.status !in Unblocking }
        if (!othersBlocking) state = state.copy(tainted = false)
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
        untracked = false
        awaitingStatus = true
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
        PolicyEffect(persist || other.persist, requestsChanged || other.requestsChanged, rebind || other.rebind)

    companion object {
        const val MAX_DENIED: Int = 32

        /** Hard cap of remembered members; more than [LoungeCommands.MAX_TRACKED_DEVICES] already blocks (V10). */
        const val MAX_MEMBERS: Int = 64
        private val Unblocking = setOf(MemberStatus.Silent, MemberStatus.Allowed)
        private val Sticky = setOf(MemberStatus.Pending, MemberStatus.Denied)
    }
}
