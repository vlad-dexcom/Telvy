package tv.telvy.data.remote.sender

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.runBlocking
import tv.telvy.core.network.NetworkConfig
import tv.telvy.data.remote.Inbound
import tv.telvy.data.remote.LoungeCommands
import tv.telvy.data.remote.LoungeFraming
import tv.telvy.data.remote.api.RemoteCommand
import tv.telvy.data.remote.api.sender.TvPlayState
import tv.telvy.data.remote.createLoungeHttpClient
import tv.telvy.data.remote.testing.RemoteFixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** The PR-S1 recordings of the real Lounge (fixtures README "Sender side"). */
class SenderFixturesTest {
    private val now = Instant.fromEpochMilliseconds(1_800_000_000_000)

    @Test
    fun senderAcS2RecordedGetScreenParses() = runBlocking {
        val engine = MockEngine { respond(RemoteFixtures.lounge("sender-get-screen.json"), HttpStatusCode.OK) }
        val api = LoungeRemoteApi(createLoungeHttpClient(NetworkConfig(userAgent = "t", maxRetries = 0), engine))
        val screen = checkNotNull(api.getScreen("123456789012"))
        assertEquals("screenIdSYNTH1", screen.screenId)
        assertEquals("Telvy (macOS)", screen.name)
        // The real Lounge sends `expiration` as a string.
        val expiration = Regex(""""expiration":"(\d+)"""").find(RemoteFixtures.lounge("sender-get-screen.json"))!!
        assertEquals(Instant.fromEpochMilliseconds(expiration.groupValues[1].toLong()), screen.token.expiration)
    }

    @Test
    fun senderAcS20RecordedBindOpenAndPollMapToState() {
        val open = LoungeFraming.parseBody(RemoteFixtures.lounge("sender-bind-open.txt"))
        assertEquals(
            listOf("c", "S", "loungeStatus", "playlistModified", "onAutoplayModeChanged", "onPlaylistModeChanged"),
            open.map { it.name },
        )
        val presence = assertIs<SenderInbound.ScreenPresence>(SenderStateReducer.reduce(open[2], null, now))
        assertTrue(presence.online)
        open.drop(3).forEach { assertIs<SenderInbound.Ignored>(SenderStateReducer.reduce(it, null, now)) }
        val chunks = runBlocking {
            val channel = ByteReadChannel(RemoteFixtures.lounge("sender-poll.txt"))
            generateSequence { runBlocking { LoungeFraming.readChunk(channel) } }.toList().flatten()
        }
        val nowPlaying = chunks.single { it.name == "nowPlaying" }
        val playback = assertIs<SenderInbound.Playback>(SenderStateReducer.reduce(nowPlaying, null, now)).playback
        assertNull(playback.videoId)
        assertEquals(TvPlayState.Idle, playback.state)
        assertNull(playback.duration)
    }

    /**
     * AC-S17 on the recording: the Lounge rewrites `setPlaylist` (adds `listId`, integer `currentTime`);
     * still valid.
     */
    @Test
    fun senderAcS17RecordedCommandsAsTheScreenSawThem() {
        val chunks = runBlocking {
            val channel = ByteReadChannel(RemoteFixtures.lounge("sender-seen-by-screen.txt"))
            generateSequence { runBlocking { LoungeFraming.readChunk(channel) } }.toList().flatten()
        }
        val commands = chunks.mapNotNull { (LoungeCommands.map(it, null) as? Inbound.Command)?.command }
        assertEquals(5, commands.size)
        val play = assertIs<RemoteCommand.PlayQueue>(commands[0])
        assertEquals(12.seconds, play.start)
        assertEquals(
            listOf(
                RemoteCommand.Pause,
                RemoteCommand.SeekTo(30.seconds),
                RemoteCommand.SetVolume(40, false),
                RemoteCommand.Stop
            ),
            commands.drop(1),
        )
    }
}
