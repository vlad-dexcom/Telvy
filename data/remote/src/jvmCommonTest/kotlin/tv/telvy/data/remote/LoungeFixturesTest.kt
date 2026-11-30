package tv.telvy.data.remote

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import tv.telvy.data.remote.api.RemoteCommand
import tv.telvy.data.remote.testing.RemoteFixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LoungeFixturesTest {
    /** AC-10 with the recorded session-open and poll fixtures. */
    @Test
    fun ac10RecordedFixturesParse() {
        val open = LoungeFraming.parseBody(RemoteFixtures.lounge("bind-open.txt"))
        assertEquals(listOf("c", "S", "loungeStatus", "getNowPlaying", "getDiscoveryDeviceId"), open.map { it.name })
        assertEquals((0L..4L).toList(), open.map { it.arrayId })
        assertEquals("SIDSYNTH0001", (open[0].payload[0] as JsonPrimitive).content)
        // The screen itself is listed in loungeStatus and is not tracked as a remote.
        assertEquals(emptyList(), (LoungeCommands.map(open[2], null, "DEVICEIDSYNTH0001") as Inbound.Status).devices)
        val polls = runBlocking {
            val channel = io.ktor.utils.io.ByteReadChannel(RemoteFixtures.lounge("poll-noop.txt"))
            generateSequence { runBlocking { LoungeFraming.readChunk(channel) } }.toList()
        }
        assertEquals(listOf(listOf("noop"), listOf("noop")), polls.map { chunk -> chunk.map { it.name } })
    }

    /** AC-18 with the phone fixture: ctt/params/playerParams are in the fixture and nowhere in the command. */
    @Test
    fun ac18PhoneFixtureMapsWithoutCredentials() {
        val messages = LoungeFraming.parseBody(RemoteFixtures.lounge("remote-connected-set-playlist.synthetic.txt"))
        val joined = assertIs<Inbound.Joined>(LoungeCommands.map(messages[0], null))
        assertEquals("REMOTEIDSYNTH0001", joined.device.id)
        assertEquals("Pixel Synth", joined.device.name)
        val play = assertIs<RemoteCommand.PlayQueue>((LoungeCommands.map(messages[1], null) as Inbound.Command).command)
        assertEquals(3, play.queue.videoIds.size)
        assertEquals(1, play.queue.currentIndex)
        val raw = RemoteFixtures.lounge("remote-connected-set-playlist.synthetic.txt")
        listOf("CTTSECRETSYNTH0001", "PARAMSSECRETSYNTH", "PLAYERPARAMSSYNTH").forEach { secret ->
            assertTrue(secret in raw)
            assertTrue(secret !in "$play ${play.queue.videoIds}")
        }
    }

    /**
     * AC-28/AC-31, P1 with the recorded relay (PR-R2): a sender's forged `remoteDisconnected` and `loungeStatus`
     * reach the screen like the Lounge's own; replayed mid-session, they remove nobody and only ask for a re-bind.
     */
    @Test
    fun ac31RecordedRelayedMessagesRemoveNobody() {
        val messages = runBlocking {
            val channel = io.ktor.utils.io.ByteReadChannel(RemoteFixtures.lounge("relayed-by-sender.txt"))
            generateSequence { runBlocking { LoungeFraming.readChunk(channel) } }.toList().flatten()
        }
        assertEquals(
            listOf("remoteConnected", "remoteDisconnected", "remoteConnected", "loungeStatus"),
            messages.map { it.name },
        )
        val policy = PairingPolicy(PairingState(), emptyList(), kotlin.time.Clock.System) { "r" }
        policy.onStatus(emptyList(), authoritative = true)
        val effects = messages.map { message ->
            when (val inbound = LoungeCommands.map(message, null, "own")) {
                is Inbound.Joined -> policy.onJoin(inbound.device)
                is Inbound.Left -> policy.onLeave()
                is Inbound.Status -> policy.onStatus(inbound.devices, authoritative = false)
                else -> error("unexpected $inbound")
            }
        }
        assertEquals(listOf(false, true, false, true), effects.map { it.rebind })
        assertEquals(listOf("SENDERIDSYNTH0001", "FAKEIDSYNTH0001"), policy.connected.map { it.id.value })
        assertTrue(policy.commandsBlocked)
    }

    @Test
    fun dialFixturesMatchTheParsers() {
        val search = RemoteFixtures.dial("m-search.synthetic.txt").toByteArray()
        assertEquals(SsdpResponder.DIAL_ST, SsdpResponder.parse(search, search.size)?.st)
        val body = RemoteFixtures.dial("launch-body.synthetic.txt")
        assertTrue(Validation.isPairingCode(DialHttpServer.formField(body, "pairingCode")!!))
    }
}
