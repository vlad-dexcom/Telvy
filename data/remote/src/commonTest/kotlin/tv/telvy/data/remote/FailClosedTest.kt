@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.remote

import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import tv.telvy.core.security.SecureStorage
import tv.telvy.core.security.SecureStorageUnavailableException
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.data.remote.api.LinkCodeState
import tv.telvy.data.remote.api.RemoteControlState
import tv.telvy.data.remote.api.RemoteDeviceKind
import tv.telvy.data.remote.api.RemoteError
import tv.telvy.data.remote.api.RemoteResult
import tv.telvy.data.remote.api.UnavailableReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** SecureStorage whose writes can be made to fail (reads keep working). */
class FailingWriteStorage : SecureStorage {
    private val delegate = InMemorySecureStorage()
    var failWrites = false

    override suspend fun put(key: String, value: ByteArray) {
        if (failWrites) throw SecureStorageUnavailableException("write refused")
        delegate.put(key, value)
    }

    override suspend fun get(key: String): ByteArray? = delegate.get(key)

    override suspend fun remove(key: String) {
        if (failWrites) throw SecureStorageUnavailableException("write refused")
        delegate.remove(key)
    }

    override suspend fun isAvailable(): Boolean = true
}

class FailClosedTest {
    private val unavailable = RemoteControlState.Unavailable(UnavailableReason.SecureStorageUnavailable)

    private fun status(devices: String?): Inbound {
        val args = devices?.let { JsonObject(mapOf("devices" to JsonPrimitive(it))) } ?: JsonObject(emptyMap())
        return LoungeCommands.map(LoungeMessage(1, "loungeStatus", listOf(args)), null, "own-device")
    }

    private suspend fun RemoteEnv.playCount(): Int {
        val before = commands.size
        server.sendCommand("play", emptyMap())
        settle()
        return commands.size - before
    }

    /** AC-31 (B1): a malformed status never untracks members; only this screen's own entry is excluded. */
    @Test
    fun ac31MalformedLoungeStatusIsRejectedAndOnlyTheOwnEntryIsExcluded() {
        assertIs<Inbound.Rejected>(status(null))
        assertIs<Inbound.Rejected>(status("not json"))
        assertIs<Inbound.Rejected>(status("{\"a\":1}"))
        assertIs<Inbound.Rejected>(status("[{\"id\":\"a\"}, 5]"))
        assertIs<Inbound.Rejected>(status("[{\"id\":{\"x\":1}}]"))
        val tracked = assertIs<Inbound.Status>(
            status(
                "[{\"id\":\"own-device\",\"type\":\"LOUNGE_SCREEN\"},{\"id\":\"evil\",\"type\":\"LOUNGE_SCREEN\"}," +
                    "{\"id\":\"phone\",\"type\":\"REMOTE_CONTROL\"}]",
            ),
        )
        assertEquals(listOf("evil", "phone"), tracked.devices.map { it.id })
    }

    @Test
    fun ac31MalformedStatusKeepsBlockingMembers() = runTest {
        withRemote {
            approveOne("phone-1")
            server.connectRemote("stranger", "S")
            settle()
            listOf(null, "garbage", "[{\"id\":\"phone-1\"}, 1]").forEach { devices ->
                server.sendCommand("loungeStatus", devices?.let { mapOf("devices" to it) } ?: emptyMap())
                settle()
                assertTrue(running.commandsBlocked, "$devices")
                assertEquals(0, playCount())
            }
        }
    }

    /**
     * P1 (PR-R2 recordings): the Lounge relays a sender's `remoteDisconnected`, `loungeStatus` and `remoteConnected`
     * verbatim, so they never remove a member; only the status of a bind-open response does.
     */
    @Test
    fun ac28RelayedMembershipMessagesNeverRemoveAMember() = runTest {
        withRemote {
            approveOne("phone-1")
            server.connectRemote("attacker", "A")
            settle()
            remote.dismiss(requests.single().id)
            settle()
            server.sendCommand("remoteDisconnected", mapOf("id" to "attacker", "type" to "REMOTE_CONTROL"))
            server.sendCommand(
                "loungeStatus",
                mapOf("devices" to "[{\"id\":\"phone-1\",\"name\":\"P\"}]", "queueId" to "Q"),
            )
            advance(LoungeChannel.REBIND_COOLDOWN * 3)
            assertTrue("attacker" in running.connected.map { it.id.value })
            assertTrue(running.commandsBlocked)
            assertEquals(0, playCount())
        }
    }

    /** P1: `type` is chosen by the sender; one binding as LOUNGE_SCREEN is tracked and prompted like any other. */
    @Test
    fun ac26SenderBindingAsLoungeScreenIsTracked() = runTest {
        withRemote {
            approveOne("phone-1")
            server.connectRemote("evil", "Evil", kind = "LOUNGE_SCREEN")
            settle()
            assertTrue(running.commandsBlocked)
            assertEquals(1, requests.size)
            server.sendLoungeStatus()
            settle()
            assertTrue(running.commandsBlocked)
            assertEquals(0, playCount())
        }
    }

    /** P1/T5: only one entry may carry this screen's own device_id; a second one is an impostor that blocks. */
    @Test
    fun ac31DuplicateOwnDeviceIdIsAnImpostor() {
        assertEquals(emptyList(), assertIs<Inbound.Status>(status("[{\"id\":\"own-device\"}]")).devices)
        val twice = assertIs<Inbound.Status>(status("[{\"id\":\"own-device\"},{\"id\":\"own-device\"}]"))
        val impostor = twice.devices.single()
        assertEquals(null, impostor.id)
        assertEquals(LoungeCommands.IMPOSTOR_KEY, impostor.rawKey)
        val joined = LoungeCommands.map(
            LoungeMessage(1, "remoteConnected", listOf(JsonObject(mapOf("id" to JsonPrimitive("own-device"))))),
            null,
            "own-device",
        )
        assertEquals(LoungeCommands.IMPOSTOR_KEY, assertIs<Inbound.Joined>(joined).device.rawKey)
    }

    @Test
    fun ac26SenderUsingOurOwnDeviceIdBlocksAndIsNeverPrompted() = runTest {
        val storage = InMemorySecureStorage()
        withRemote(RemoteEnv(this, storage = storage)) {
            approveOne("phone-1")
            val own = checkNotNull(RemoteStore(storage).identity()).deviceId
            server.connectRemote(own, "Telvy (macOS)", kind = "LOUNGE_SCREEN")
            settle()
            assertTrue(requests.isEmpty())
            assertTrue(running.commandsBlocked)
            assertTrue(running.tainted)
            assertEquals(0, playCount())
            // The status now lists our ID twice: still blocked.
            server.sendLoungeStatus()
            settle()
            assertTrue(running.commandsBlocked)
            assertEquals(0, playCount())
            // Once the impostor is gone, the next bind-open status lists our ID once and commands flow again.
            server.disconnectRemote(own)
            advance(LoungeChannel.REBIND_COOLDOWN + 1.seconds)
            assertFalse(running.commandsBlocked)
            assertEquals(1, playCount())
        }
    }

    /** P6: a new bind session is blocked until a valid loungeStatus arrived. */
    @Test
    fun ac28NewBindSessionIsBlockedUntilAValidStatus() = runTest {
        withRemote {
            approveOne("phone-1")
            assertEquals(1, playCount())
            server.omitLoungeStatusOnBind = true
            server.expireSession()
            advance(3.seconds)
            assertTrue(running.commandsBlocked)
            assertEquals(0, playCount())
            // A mid-session loungeStatus may be relayed by a sender (PR-R2 recordings): it cannot end the blocking.
            server.sendCommand("loungeStatus", mapOf("devices" to "[{\"id\":\"phone-1\",\"name\":\"P\"}]"))
            settle()
            assertTrue(running.commandsBlocked)
            assertEquals(0, playCount())
            // The screen keeps opening new sessions (at most one per cooldown) until a bind-open status arrives.
            server.omitLoungeStatusOnBind = false
            advance(LoungeChannel.REBIND_COOLDOWN + 1.seconds)
            assertFalse(running.commandsBlocked)
            assertEquals(1, playCount())
        }
        val policy = PairingPolicy(PairingState(), emptyList(), Clock.System) { "r" }
        assertTrue(policy.commandsBlocked)
        policy.onStatus(emptyList(), authoritative = true)
        assertFalse(policy.commandsBlocked)
        policy.sessionStarted()
        assertTrue(policy.commandsBlocked)
    }

    /** P7 + §3.5 (B2): a failed write of an approval never unblocks; the session stops as Unavailable. */
    @Test
    fun ac27ApprovalIsCommittedOnlyAfterItIsPersisted() = runTest {
        val storage = FailingWriteStorage()
        withRemote(RemoteEnv(this, storage = storage)) {
            server.connectRemote("phone-1", "P")
            settle()
            val request = requests.single()
            storage.failWrites = true
            assertEquals(RemoteResult.Failed(RemoteError.SecureStorageUnavailable), remote.approve(request.id))
            settle()
            assertEquals(0, playCount())
            assertTrue(commands.isEmpty())
            assertEquals(unavailable, state)
            assertEquals(0, server.openPolls)
        }
    }

    /** P4 + §3.5 (B2): if the taint cannot be persisted, no request is emitted and the session stops. */
    @Test
    fun ac26FailedTaintWriteEmitsNoRequestAndStops() = runTest {
        val storage = FailingWriteStorage()
        withRemote(RemoteEnv(this, storage = storage)) {
            storage.failWrites = true
            server.connectRemote("stranger", "S")
            settle()
            assertEquals(unavailable, state)
            assertTrue(requests.isEmpty())
            assertEquals(0, server.openPolls)
        }
    }

    /** §3.1: linkCodes() never throws; a failed counter write is Failed(SecureStorageUnavailable). */
    @Test
    fun ac17LinkCodeStorageFailureIsReportedNotThrown() = runTest {
        val storage = FailingWriteStorage()
        withRemote(RemoteEnv(this, storage = storage)) {
            storage.failWrites = true
            val states = remote.linkCodes().take(2).toList()
            assertEquals(LinkCodeState.Failed(RemoteError.SecureStorageUnavailable), states[1])
            // Failures are rate limited too: a retry within 30 s makes no request.
            settle()
            val requested = count("pairing/get_pairing_code")
            remote.linkCodes().take(2).toList()
            assertEquals(requested, count("pairing/get_pairing_code"))
        }
    }

    /** AC-24 / T10: queries answered with a POST share the command rate limit. */
    @Test
    fun ac24QueriesAreRateLimited() = runTest {
        withRemote {
            approveOne()
            advance(1.seconds)
            val before = server.outgoing.size
            repeat(50) {
                server.sendCommand("getNowPlaying", emptyMap())
                advance(20.milliseconds)
            }
            advance(1.seconds)
            assertTrue(server.outgoing.size - before <= 30, "answered ${server.outgoing.size - before}")
        }
    }

    /** AC-70 (§7 decision 15): Allow clears the taint only when no other unapproved device is in the lounge. */
    @Test
    fun ac70ApprovalWithoutOtherUnapprovedDevicesClearsTheTaint() = runTest {
        val storage = InMemorySecureStorage()
        withRemote(RemoteEnv(this, storage = storage)) {
            server.connectRemote("phone-1", "P")
            settle()
            assertTrue(running.tainted)
            remote.approve(requests.single().id)
            settle()
            assertFalse(running.tainted)
            assertFalse(RemoteStore(storage).pairingState().tainted)
            // The next reconnect of that known phone is silent.
            server.disconnectRemote("phone-1")
            settle()
            server.connectRemote("phone-1", "P")
            settle()
            assertTrue(requests.isEmpty())
            assertFalse(running.commandsBlocked)
        }
    }

    @Test
    fun ac70ApprovalWhileAnotherUnapprovedDeviceIsPresentKeepsTheTaint() = runTest {
        withRemote {
            server.connectRemote("phone-1", "P")
            server.connectRemote("stranger", "S")
            settle()
            remote.approve(requests.first { it.device.id.value == "phone-1" }.id)
            settle()
            assertTrue(running.tainted)
            // Dismissed (still present) also keeps it.
            remote.dismiss(requests.single().id)
            server.connectRemote("phone-2", "Q")
            settle()
            remote.approve(requests.single().id)
            settle()
            assertTrue(running.tainted)
        }
    }

    @Test
    fun ac70TaintClearIsPersistedBeforeItIsCommitted() = runTest {
        val storage = FailingWriteStorage()
        withRemote(RemoteEnv(this, storage = storage)) {
            server.connectRemote("phone-1", "P")
            settle()
            storage.failWrites = true
            remote.approve(requests.single().id)
            settle()
            assertEquals(unavailable, state)
        }
        assertTrue(RemoteStore(storage).pairingState().tainted)
        // In memory, a failed commit rolls everything back (status, taint, counter).
        val policy = PairingPolicy(PairingState(), emptyList(), Clock.System) { "r" }
        policy.onStatus(emptyList(), authoritative = true)
        policy.onJoin(LoungeDevice("p", "p", "P", RemoteDeviceKind.Phone))
        val snapshot = policy.snapshot()
        policy.approve(policy.requests.single().id)
        assertFalse(policy.state.tainted)
        policy.restore(snapshot)
        assertTrue(policy.state.tainted)
        assertTrue(policy.commandsBlocked)
        assertEquals(1, policy.requests.size)
    }
}
