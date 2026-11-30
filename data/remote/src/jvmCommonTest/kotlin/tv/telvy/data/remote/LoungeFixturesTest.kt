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

    @Test
    fun dialFixturesMatchTheParsers() {
        val search = RemoteFixtures.dial("m-search.synthetic.txt").toByteArray()
        assertEquals(SsdpResponder.DIAL_ST, SsdpResponder.parse(search, search.size)?.st)
        val body = RemoteFixtures.dial("launch-body.synthetic.txt")
        assertTrue(Validation.isPairingCode(DialHttpServer.formField(body, "pairingCode")!!))
    }
}
