@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.remote

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import tv.telvy.core.security.getString
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.data.remote.api.DiscoveryStatus
import tv.telvy.data.remote.api.LinkCodeState
import tv.telvy.data.remote.api.PairingRequest
import tv.telvy.data.remote.api.PairingVia
import tv.telvy.data.remote.api.RemoteCommand
import tv.telvy.data.remote.api.RemoteControl
import tv.telvy.data.remote.api.RemoteDeviceKind
import tv.telvy.data.remote.api.RemoteResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Captures the DIAL launch callback, so tests can simulate an accepted `POST /apps/YouTube`. */
class FakeDiscovery : RemoteDiscovery {
    var launch: (suspend (String) -> DialLaunchResult)? = null

    override suspend fun run(
        screenName: String,
        udn: String,
        onLaunch: suspend (pairingCode: String) -> DialLaunchResult,
        onStatus: (DiscoveryStatus) -> Unit,
    ) {
        launch = onLaunch
        onStatus(DiscoveryStatus.Advertising)
        awaitCancellation()
    }
}

class PairingPolicyTest {
    private val play = mapOf<String, String>()

    private fun RemoteEnv.request(id: String): PairingRequest = requests.single { it.device.id.value == id }

    private suspend fun RemoteEnv.dialLaunch(
        discovery: FakeDiscovery,
        code: String = "abcd-1234-efgh",
    ): DialLaunchResult {
        val result = checkNotNull(discovery.launch)(code)
        settle()
        return result
    }

    private suspend fun RemoteEnv.playCount(): Int {
        val before = commands.size
        server.sendCommand("play", play)
        settle()
        return commands.size - before
    }

    private suspend fun RemoteEnv.pairingState(): PairingState =
        RemoteStore(storage).pairingState()

    /** Records whether the taint was persisted while no pairing request was published yet (P4). */
    private class TaintOrderStorage : tv.telvy.core.security.SecureStorage {
        private val delegate = InMemorySecureStorage()
        var taintWrittenBeforeRequest: Boolean? = null
        lateinit var env: RemoteEnv

        override suspend fun put(key: String, value: ByteArray) {
            if (key == RemoteStore.APPROVED && "\"tainted\":true" in value.decodeToString()) {
                taintWrittenBeforeRequest = taintWrittenBeforeRequest ?: env.remote.pairingRequests.value.isEmpty()
            }
            delegate.put(key, value)
        }

        override suspend fun get(key: String): ByteArray? = delegate.get(key)

        override suspend fun remove(key: String) = delegate.remove(key)

        override suspend fun isAvailable(): Boolean = true
    }

    @Test
    fun ac26UnknownDevicePromptsBlocksAndPersistsTaintFirst() = runTest {
        val storage = TaintOrderStorage()
        val env = RemoteEnv(this, storage = storage)
        storage.env = env
        withRemote(env) {
            server.connectRemote("phone-1", "Phone")
            settle()
            val request = request("phone-1")
            assertFalse(request.claimsApprovedId)
            assertTrue(running.commandsBlocked)
            assertEquals(true, storage.taintWrittenBeforeRequest)
            assertTrue(running.tainted)
            server.sendCommand("setPlaylist", mapOf("videoId" to "dQw4w9WgXcQ"))
            server.sendCommand("play", play)
            settle()
            assertTrue(commands.isEmpty())
        }
    }

    @Test
    fun ac27ApproveStoresTheDeviceAndUnblocks() = runTest {
        val storage = InMemorySecureStorage()
        withRemote(RemoteEnv(this, storage = storage)) {
            server.connectRemote("phone-1", "My Phone")
            settle()
            assertEquals(RemoteResult.Ok, remote.approve(request("phone-1").id))
            settle()
            assertFalse(running.commandsBlocked)
            assertEquals(listOf("phone-1"), running.approved.map { it.id.value })
            assertTrue(assertNotNull(storage.getString(RemoteStore.APPROVED)).contains("phone-1"))
            assertEquals(1, playCount())
            assertEquals(RemoteCommand.Play, commands.single())
        }
    }

    @Test
    fun ac28OneUnapprovedDeviceBlocksEveryCommand() = runTest {
        withRemote {
            approveOne("phone-1")
            server.connectRemote("stranger", "Stranger")
            settle()
            assertTrue(running.commandsBlocked)
            assertEquals(0, playCount())
            server.disconnectRemote("stranger")
            settle()
            assertFalse(running.commandsBlocked)
            assertEquals(1, playCount())
        }
    }

    @Test
    fun ac29DenyRotatesIdentityAndBlocksTheIdPersistently() = runTest {
        val storage = InMemorySecureStorage()
        withRemote(RemoteEnv(this, storage = storage)) {
            approveOne("phone-1")
            val oldScreen = storage.getString(RemoteStore.SCREEN_ID)
            val oldDevice = storage.getString(RemoteStore.DEVICE_ID)
            server.connectRemote("attacker", "Attacker")
            settle()
            assertEquals(RemoteResult.Ok, remote.deny(request("attacker").id))
            settle()
            assertEquals(2, count("pairing/generate_screen_id"))
            assertNotEquals(oldScreen, storage.getString(RemoteStore.SCREEN_ID))
            assertNotEquals(oldDevice, storage.getString(RemoteStore.DEVICE_ID))
            assertTrue(assertNotNull(storage.getString(RemoteStore.DENIED)).contains("attacker"))
            assertTrue(running.approved.isEmpty())
            assertFalse(running.tainted)
            assertEquals(0, pairingState().pendingRegistrations)
            assertTrue(running.connected.isEmpty())
            // The new identity never reuses the old token (it was bound to the old screen ID).
            val binds = server.requests.filter { it.path == "bc/bind" }.map { it.query["loungeIdToken"] }
            assertNotEquals(binds.first(), binds.last())
            val stored = assertNotNull(storage.getString(RemoteStore.TOKEN))
            assertNotEquals(binds.first(), stored.substringAfter("\"token\":\"").substringBefore("\""))
            // The denied ID joins the new identity: no prompt, blocked while present.
            server.connectRemote("attacker", "Attacker")
            settle()
            assertTrue(requests.isEmpty())
            assertTrue(running.commandsBlocked)
        }
        // Also after a process restart.
        withRemote(RemoteEnv(this, storage = storage)) {
            server.connectRemote("attacker", "Attacker")
            settle()
            assertTrue(requests.isEmpty())
            assertTrue(running.commandsBlocked)
            remote.resetPairing()
            settle()
            assertEquals(null, storage.get(RemoteStore.DENIED))
            server.connectRemote("attacker", "Attacker")
            settle()
            assertEquals(1, requests.size)
        }
    }

    @Test
    fun ac29DismissKeepsTheDeviceBlockedAndTaintedWithoutRotation() = runTest {
        withRemote {
            server.connectRemote("stranger", "Stranger")
            settle()
            assertEquals(RemoteResult.Ok, remote.dismiss(request("stranger").id))
            settle()
            assertTrue(requests.isEmpty())
            assertTrue(running.commandsBlocked)
            assertTrue(running.tainted)
            assertEquals(1, count("pairing/generate_screen_id"))
        }
    }

    @Test
    fun ac30ApprovedDeviceRejoinsSilentlyAfterRestart() = runTest {
        val storage = InMemorySecureStorage()
        // Approve without ever tainting: a link code display session, then the join, then Allow.
        withRemote(RemoteEnv(this, storage = storage)) {
            val code = remote.linkCodes().filterIsInstance<LinkCodeState.Code>().first()
            assertEquals(12, code.digits.length)
            server.connectRemote("phone-1", "Phone")
            settle()
            remote.approve(request("phone-1").id)
            settle()
            // Allowed with no other unapproved device present: the taint is cleared (P7, decision 15).
        }
        withRemote(RemoteEnv(this, storage = storage)) {
            assertEquals(0, pairingState().pendingRegistrations)
            server.connectRemote("phone-1", "Phone")
            settle()
            assertTrue(requests.isEmpty())
            assertFalse(running.commandsBlocked)
            assertEquals(listOf("phone-1"), running.connected.map { it.id.value })
            assertEquals(1, playCount())
        }
    }

    @Test
    fun ac31LoungeStatusIsAuthoritative() = runTest {
        withRemote {
            approveOne("phone-1")
            server.connectRemote("phone-2", "Second")
            settle()
            assertEquals(2, running.connected.size)
            // A mid-session loungeStatus without phone-2 may be relayed by a sender: it removes nobody, it only makes
            // the screen open a new bind session, whose status (phone-2 still there) is the member list (P1).
            val status = "[{\"id\":\"phone-1\",\"name\":\"Phone\"}]"
            val binds = server.requests.count { it.path == "bc/bind" && it.query["SID"] == null }
            server.sendCommand("loungeStatus", mapOf("devices" to status))
            settle()
            assertEquals(binds + 1, server.requests.count { it.path == "bc/bind" && it.query["SID"] == null })
            assertEquals(listOf("phone-1", "phone-2"), running.connected.map { it.id.value })
            assertTrue(running.commandsBlocked)
            // phone-2 really leaves: the next bind-open status no longer lists it.
            server.disconnectRemote("phone-2")
            advance(LoungeChannel.REBIND_COOLDOWN + 1.seconds)
            assertEquals(listOf("phone-1"), running.connected.map { it.id.value })
            assertTrue(requests.isEmpty())
            assertFalse(running.commandsBlocked)
        }
    }

    @Test
    fun ac32PromptLimits() = runTest {
        withRemote {
            (1..4).forEach { server.connectRemote("d$it", "D$it") }
            settle()
            assertEquals(RemoteControl.MAX_PENDING_REQUESTS, requests.size)
            assertTrue(requests.none { it.device.id.value == "d4" })
            // Same device: at most one prompt per 60 s.
            remote.dismiss(request("d1").id)
            settle()
            server.connectRemote("d1", "D1")
            settle()
            assertTrue(requests.none { it.device.id.value == "d1" })
            advance(61.seconds)
            server.connectRemote("d1", "D1")
            settle()
            assertTrue(requests.any { it.device.id.value == "d1" })
        }
        // More than 16 tracked devices keep commands blocked, even if every one of them is approved.
        val approved = (1..17).map { ApprovedEntry("a$it", "A", RemoteDeviceKind.Phone, 0) }
        val policy = PairingPolicy(PairingState(approved), emptyList(), Clock.System) { "r" }
        policy.onStatus(emptyList(), authoritative = true)
        (1..16).forEach { policy.onJoin(LoungeDevice("a$it", "a$it", "A", RemoteDeviceKind.Phone)) }
        assertFalse(policy.commandsBlocked)
        policy.onJoin(LoungeDevice("a17", "a17", "A", RemoteDeviceKind.Phone))
        assertTrue(policy.commandsBlocked)
        val remaining = (2..17).map { LoungeDevice("a$it", "a$it", "A", RemoteDeviceKind.Phone) }
        policy.onStatus(remaining, authoritative = true)
        assertFalse(policy.commandsBlocked)
        // Beyond the hard tracking cap the extra joins are untracked: blocked until an authoritative loungeStatus,
        // even if every tracked member leaves.
        val capped = PairingPolicy(PairingState(), emptyList(), Clock.System) { "r" }
        val devices = (1..PairingPolicy.MAX_MEMBERS + 1).map {
            LoungeDevice(null, "?k$it", "", RemoteDeviceKind.Unknown)
        }
        devices.forEach { capped.onJoin(it) }
        assertTrue(capped.onLeave().rebind)
        assertTrue(capped.commandsBlocked)
        capped.onStatus(emptyList(), authoritative = true)
        assertFalse(capped.commandsBlocked)
    }

    /** P1/P6: two sessions under one sender-chosen ID; one leave must not hide the other. */
    @Test
    fun ac28SecondSessionUnderTheSameIdKeepsBlocking() = runTest {
        withRemote {
            server.connectRemote("x", "X")
            settle()
            remote.dismiss(request("x").id)
            server.connectRemote("x", "X")
            server.disconnectRemote("x")
            settle()
            assertTrue(running.commandsBlocked)
        }
        val storage = InMemorySecureStorage()
        val approvedP = ApprovedEntry("phone-P", "P", RemoteDeviceKind.Phone, 0)
        RemoteStore(storage).savePairingState(PairingState(listOf(approvedP)))
        withRemote(RemoteEnv(this, storage = storage)) {
            server.connectRemote("phone-P", "Phone")
            settle()
            assertFalse(running.commandsBlocked)
            // An attacker joins as P (prompted: P's join is no longer silent once an unknown session exists), then the
            // real P leaves: the attacker's session is still there and still blocks.
            server.connectRemote("stranger", "S")
            settle()
            remote.dismiss(request("stranger").id)
            server.connectRemote("phone-P", "Phone")
            settle()
            assertTrue(request("phone-P").claimsApprovedId)
            server.disconnectRemote("phone-P")
            server.disconnectRemote("stranger")
            settle()
            assertTrue(running.commandsBlocked)
            assertEquals(0, playCount())
        }
    }

    /** V8 + P4: a device without a valid ID is unapproved, so it taints the identity like any unknown join. */
    @Test
    fun ac26InvalidIdDevicesBlockAndTaint() = runTest {
        withRemote {
            server.connectRemote("bad id!", "Bad")
            settle()
            assertTrue(requests.isEmpty())
            assertTrue(running.commandsBlocked)
            assertTrue(running.tainted)
            assertTrue(pairingState().tainted)
            // A relayed remoteDisconnected removes nobody; a real leave shows in the next bind-open status.
            server.sendCommand("remoteDisconnected", mapOf("id" to "bad id!"))
            settle()
            assertTrue(running.commandsBlocked)
            server.disconnectRemote("bad id!")
            advance(LoungeChannel.REBIND_COOLDOWN + 1.seconds)
            assertFalse(running.commandsBlocked)
            assertTrue(running.tainted)
        }
    }

    @Test
    fun ac33StoredListsAreBoundedAndSmall() = runTest {
        val clock = object : Clock {
            override fun now(): Instant = Instant.fromEpochMilliseconds(0)
        }
        var n = 0
        val policy = PairingPolicy(PairingState(), emptyList(), clock) { "r${n++}" }
        val store = RemoteStore(InMemorySecureStorage())
        repeat(40) { i ->
            val id = "d".repeat(100) + i
            policy.onJoin(LoungeDevice(id, id, "\u4E2D".repeat(40), RemoteDeviceKind.Phone))
            policy.approve(policy.requests.single().id)
            policy.onStatus(emptyList(), authoritative = true)
        }
        assertEquals(RemoteControl.MAX_APPROVED_DEVICES, policy.state.approved.size)
        assertEquals("d".repeat(100) + 39, policy.state.approved.last().id)
        policy.trimApproved(store::fits)
        store.savePairingState(policy.state)
        assertTrue(store.fits(policy.state))
        repeat(40) { i ->
            val id = "z".repeat(120) + i
            policy.onJoin(LoungeDevice(id, id, "Z", RemoteDeviceKind.Phone))
            policy.deny(policy.requests.single().id)
            policy.rotate(clearDenied = false)
        }
        assertTrue(policy.denied.size <= PairingPolicy.MAX_DENIED)
        policy.trimDenied(store::fits)
        store.saveDenied(policy.denied)
        assertTrue(store.fits(policy.denied))
        assertEquals("z".repeat(120) + 39, policy.denied.last())
    }

    @Test
    fun ac65SpoofingWithACopiedApprovedIdIsPrompted() = runTest {
        // Base scenario: P approved and present; A registers via DIAL, joins unknown, is dismissed, rejoins as P.
        spoofScenario(this) { discovery ->
            dialLaunch(discovery)
            server.connectRemote("attacker", "Attacker")
            settle()
            remote.dismiss(request("attacker").id)
            server.disconnectRemote("attacker")
            settle()
            server.connectRemote("phone-P", "Phone")
            settle()
        }
        // (a) A joins with P's ID right after its DIAL registration.
        spoofScenario(this) { discovery ->
            dialLaunch(discovery)
            server.connectRemote("phone-P", "Phone")
            settle()
        }
        // (b) A rejoins with P's ID 24 h later without a new registration (taint from its first join).
        spoofScenario(this) { _ ->
            server.connectRemote("attacker", "Attacker")
            settle()
            remote.dismiss(request("attacker").id)
            server.disconnectRemote("attacker")
            server.disconnectRemote("phone-P")
            settle()
            advance(24.hours)
            server.connectRemote("phone-P", "Phone")
            settle()
        }
        // (c) A joins with P's ID while another unapproved device is present.
        spoofScenario(this) { _ ->
            server.connectRemote("other", "Other")
            settle()
            remote.dismiss(request("other").id)
            server.disconnectRemote("phone-P")
            settle()
            server.connectRemote("phone-P", "Phone")
            settle()
        }
    }

    /** P is approved on an untainted identity and present; [attack] runs; then the prompt and Deny are checked. */
    private suspend fun spoofScenario(scope: TestScope, attack: suspend RemoteEnv.(FakeDiscovery) -> Unit) {
        val discovery = FakeDiscovery()
        val storage = InMemorySecureStorage()
        val stored = RemoteStore(storage)
        stored.savePairingState(PairingState(listOf(ApprovedEntry("phone-P", "Phone", RemoteDeviceKind.Phone, 0))))
        scope.withRemote(RemoteEnv(scope, storage = storage, discovery = discovery)) {
            server.connectRemote("phone-P", "Phone")
            settle()
            assertTrue(requests.isEmpty())
            assertFalse(running.commandsBlocked)
            attack(discovery)
            val prompt = request("phone-P")
            assertTrue(prompt.claimsApprovedId)
            assertTrue(running.commandsBlocked)
            assertEquals(0, playCount())
            remote.deny(prompt.id)
            settle()
            assertTrue(running.connected.isEmpty())
            assertEquals(2, count("pairing/generate_screen_id"))
        }
    }

    @Test
    fun ac66RegistrationCounter() = runTest {
        val discovery = FakeDiscovery()
        val storage = InMemorySecureStorage()
        RemoteStore(storage).savePairingState(
            PairingState(listOf(ApprovedEntry("phone-P", "Phone", RemoteDeviceKind.Phone, 0))),
        )
        withRemote(RemoteEnv(this, storage = storage, discovery = discovery)) {
            assertEquals(DialLaunchResult.Created, dialLaunch(discovery))
            assertEquals(1, pairingState().pendingRegistrations)
            assertEquals(1, count("pairing/register_pairing_code"))
            // A failed registration does not count.
            server.failNext(500)
            advance(6.seconds)
            assertEquals(DialLaunchResult.Rejected, dialLaunch(discovery))
            assertEquals(1, pairingState().pendingRegistrations)
            // One link-code display session counts once, however often its code refreshes.
            val job = scope.backgroundScope.launch(dispatcher) { remote.linkCodes().collect { } }
            settle()
            assertEquals(2, pairingState().pendingRegistrations)
            advance(540.seconds)
            assertEquals(2, pairingState().pendingRegistrations)
            job.cancel()
            // With the counter > 0, an approved ID is prompted, with the spoofing warning.
            server.connectRemote("phone-P", "Phone")
            settle()
            val first = request("phone-P")
            assertTrue(first.claimsApprovedId)
            assertEquals(PairingVia.LinkCode, first.via)
            remote.approve(first.id)
            settle()
            assertEquals(1, pairingState().pendingRegistrations)
            server.connectRemote("phone-2", "Second")
            settle()
            remote.approve(request("phone-2").id)
            settle()
            assertEquals(0, pairingState().pendingRegistrations)
        }
        // Back to 0 on an untainted identity: an approved ID joins silently.
        val stored = RemoteStore(storage)
        stored.savePairingState(stored.pairingState().copy(tainted = false))
        withRemote(RemoteEnv(this, storage = storage)) {
            server.connectRemote("phone-P", "Phone")
            settle()
            assertTrue(requests.isEmpty())
            assertFalse(running.commandsBlocked)
        }
        // The counter is capped at 20.
        val policy = PairingPolicy(PairingState(), emptyList(), Clock.System) { "r" }
        repeat(30) { policy.registrationIssued(PairingVia.Discovery) }
        assertEquals(PairingState.MAX_PENDING_REGISTRATIONS, policy.state.pendingRegistrations)
    }
}
