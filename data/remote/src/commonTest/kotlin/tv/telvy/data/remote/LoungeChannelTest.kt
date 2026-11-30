@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.remote

import io.ktor.client.request.get
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import tv.telvy.core.model.VideoId
import tv.telvy.data.remote.api.LinkCodeState
import tv.telvy.data.remote.api.LoungeStatus
import tv.telvy.data.remote.api.RemoteError
import tv.telvy.data.remote.api.RemotePlayState
import tv.telvy.data.remote.api.RemotePlaybackStatus
import tv.telvy.data.remote.api.RemotePlaybackTarget
import tv.telvy.data.remote.api.RemoteResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class LoungeChannelTest {
    private fun frame(json: String) = "${json.encodeToByteArray().size}\n$json"

    private suspend fun read(text: String) = LoungeFraming.readChunk(ByteReadChannel(text))

    @Test
    fun ac10ParsesChunksAndRejectsEveryLimitViolation() = runTest {
        val ok = read(frame("[[3,[\"play\"]]\n,[4,[\"seekTo\",{\"newTime\":\"5\"}]]\n]\n"))
        assertEquals(listOf("play", "seekTo"), ok?.map { it.name })
        assertEquals(listOf(3L, 4L), ok?.map { it.arrayId })
        // Multi-byte characters: the length counts bytes.
        val accented = read(frame("[[1,[\"x\",\"é\"]]]"))?.single()?.payload?.single()
        assertEquals("é", (accented as? kotlinx.serialization.json.JsonPrimitive)?.content)
        val bad = listOf(
            "123456789\n[]",
            "70000\n[]",
            "10\n[[1,[\"a\"]]]",
            "99\n[[1,[\"play\"]]]",
            frame("not json"),
            frame("{\"a\":1}"),
            frame("[[\"x\",[\"play\"]]]"),
            frame("[[1,[]]]"),
            frame("[[1,[\"play\"]]," + "[".repeat(16) + "]".repeat(16) + "]"),
            "12x\n[]",
        )
        bad.forEach { input -> assertFailsWith<LoungeProtocolException>(input) { read(input) } }
        // Depth 16 is accepted (the outer array, entry and body count).
        val deep = "[[1,[\"play\"," + "[".repeat(13) + "]".repeat(13) + "]]]"
        assertEquals("play", read(frame(deep))?.single()?.name)
    }

    @Test
    fun ac10ProtocolErrorEndsThePollWithoutEmittingAnything() = runTest {
        withRemote {
            approveOne()
            server.sendRaw("99999999999\n[[50,[\"play\"]]]")
            settle()
            assertTrue(commands.isEmpty())
            assertEquals(LoungeStatus.Reconnecting, running.lounge)
        }
    }

    @Test
    fun ac11BackoffDoublesAndGoesOfflineAfterFiveProtocolErrors() = runTest {
        withRemote {
            repeat(4) {
                server.sendRaw("x\n")
                settle()
                val before = count("bc/bind")
                // Each retry happens after 2^n s ± 20 %.
                val wait = (1L shl it).seconds
                advance(wait * 0.79)
                assertEquals(before, count("bc/bind"), "too early at attempt $it")
                advance(wait * 0.42)
                assertTrue(count("bc/bind") > before, "no retry at attempt $it")
            }
            server.sendRaw("x\n")
            settle()
            assertEquals(LoungeStatus.Offline, running.lounge)
            val total = server.requests.size
            advance(10.minutes)
            assertEquals(total, server.requests.size)
        }
    }

    @Test
    fun ac11BackoffIsCappedAtSixtySecondsForNetworkErrors() = runTest {
        withRemote {
            server.failNext(503, times = 20)
            server.expireSession()
            settle()
            advance(10.minutes)
            val binds = server.requests.filter { it.path == "bc/bind" }.size
            // 1+2+4+8+16+32+60+60… ≤ 600 s with −20 % jitter: well under 20 attempts.
            assertTrue(binds in 8..18, "binds=$binds")
        }
    }

    @Test
    fun ac12UnknownSidAndGoneStartANewSessionWithTheSameIdentity() = runTest {
        withRemote {
            val first = server.requests.first { it.path == "bc/bind" }
            server.expireSession()
            advance(3.seconds)
            val opens = server.requests.filter { it.path == "bc/bind" && it.method == "POST" }
                .filter { it.query["SID"] == null }
            assertEquals(2, opens.size)
            assertEquals(first.query["id"], opens.last().query["id"])
            assertEquals(first.query["loungeIdToken"], opens.last().query["loungeIdToken"])
            assertEquals(1, count("pairing/generate_screen_id"))
            assertEquals(LoungeStatus.Connected, running.lounge)
            server.failNext(410)
            server.endPoll()
            advance(3.seconds)
            assertEquals(LoungeStatus.Connected, running.lounge)
            assertEquals(1, count("pairing/get_lounge_token_batch"))
        }
    }

    @Test
    fun ac13AidIsTheLastProcessedArrayIdAndRidIncreases() = runTest {
        withRemote {
            approveOne()
            server.sendCommand("noop", emptyMap())
            server.sendCommand("play", emptyMap())
            settle()
            server.endPoll()
            settle()
            val poll = server.requests.last { it.method == "GET" }
            // Session open sent IDs 0..2, then remoteConnected (3), noop (4), play (5).
            assertEquals("5", poll.query["AID"])
            val target = FakeTarget()
            hub.register(target)
            advance(1.seconds)
            target.update { it.copy(state = RemotePlayState.Playing) }
            advance(1.seconds)
            target.update { it.copy(state = RemotePlayState.Paused) }
            advance(1.seconds)
            val rids = server.requests.filter { it.method == "POST" && it.path == "bc/bind" }
                .map { it.query["RID"]!!.toLong() }
            assertTrue(rids.size >= 3)
            assertEquals(rids.sorted(), rids)
            assertEquals(rids.size, rids.toSet().size)
        }
    }

    @Test
    fun ac14OutgoingStateHasExactlyTheListedFieldsCoalescedAndPeriodic() = runTest {
        withRemote {
            val target = FakeTarget()
            hub.register(target)
            settle()
            advance(1.seconds)
            val nowPlaying = server.outgoing.last { it.name == "nowPlaying" }
            assertEquals(
                setOf("videoId", "currentTime", "duration", "state", "listId", "currentIndex", "loadedTime"),
                nowPlaying.fields.keys,
            )
            assertEquals("dQw4w9WgXcQ", nowPlaying.fields["videoId"])
            assertEquals("2", nowPlaying.fields["state"])
            val stateChange = setOf("currentTime", "duration", "state", "loadedTime")
            mapOf(
                RemotePlayState.Unstarted to "-1",
                RemotePlayState.Ended to "0",
                RemotePlayState.Playing to "1",
                RemotePlayState.Paused to "2",
                RemotePlayState.Buffering to "3",
            ).forEach { (state, code) ->
                target.update { it.copy(state = state) }
                advance(300.milliseconds)
                val last = server.outgoing.last { it.name == "onStateChange" }
                assertEquals(stateChange, last.fields.keys)
                assertEquals(code, last.fields["state"], "$state")
            }
            // Coalescing: 40 changes in one second produce at most 4 messages.
            target.update { it.copy(state = RemotePlayState.Paused) }
            advance(1.seconds)
            val before = server.outgoing.size
            repeat(40) { i ->
                target.update { it.copy(state = if (i % 2 == 0) RemotePlayState.Playing else RemotePlayState.Paused) }
                advance(25.milliseconds)
            }
            assertTrue(server.outgoing.size - before <= 4, "sent ${server.outgoing.size - before}")
            // Periodic position report while playing, none while paused.
            target.update { it.copy(state = RemotePlayState.Playing) }
            advance(1.seconds)
            val playing = server.outgoing.size
            advance(15.seconds)
            assertEquals(3, server.outgoing.size - playing)
            target.update { it.copy(state = RemotePlayState.Paused) }
            advance(1.seconds)
            val paused = server.outgoing.size
            advance(30.seconds)
            assertEquals(paused, server.outgoing.size)
            // Idle: nowPlaying with an empty videoId and state 0.
            target.update { it.copy(videoId = null, state = RemotePlayState.Idle) }
            advance(1.seconds)
            val idle = server.outgoing.last { it.name == "nowPlaying" }
            assertEquals("", idle.fields["videoId"])
            assertEquals("0", idle.fields["state"])
        }
    }

    /** remote-control AC-46: `onHasPreviousNextChanged` reports false at the first and the last queue item. */
    @Test
    fun remoteControlAc46HasPreviousNextFollowsTheQueue() = runTest {
        withRemote {
            approveOne()
            hub.register(FakeTarget())
            val ids = "dQw4w9WgXcQ,jNQXAC9IVRw,9bZkp7q19f0"
            listOf(
                0 to ("false" to "true"),
                1 to ("true" to "true"),
                2 to ("true" to "false")
            ).forEach { (index, flags) ->
                server.sendCommand(
                    "setPlaylist",
                    mapOf("videoId" to ids.split(',')[index], "videoIds" to ids, "currentIndex" to "$index"),
                )
                advance(1.seconds)
                val last = server.outgoing.last { it.name == "onHasPreviousNextChanged" }
                assertEquals(setOf("hasPrevious", "hasNext"), last.fields.keys)
                assertEquals(flags, last.fields["hasPrevious"] to last.fields["hasNext"], "index $index")
            }
            // Moving within the queue (Next/Previous through the coordinator) is reported too.
            hub.moveTo(VideoId("jNQXAC9IVRw"))
            advance(1.seconds)
            val moved = server.outgoing.last { it.name == "onHasPreviousNextChanged" }
            assertEquals("true" to "true", moved.fields["hasPrevious"] to moved.fields["hasNext"])
        }
    }

    /** AC-14 with P6: nothing is reported while an unapproved device is in the lounge; the state follows on Allow. */
    @Test
    fun ac14NoStateIsReportedWhileCommandsAreBlocked() = runTest {
        withRemote {
            val target = FakeTarget()
            hub.register(target)
            advance(1.seconds)
            server.connectRemote("stranger", "S")
            advance(1.seconds)
            val blocked = server.outgoing.size
            target.update { it.copy(videoId = VideoId("jNQXAC9IVRw"), state = RemotePlayState.Playing) }
            advance(20.seconds)
            assertEquals(blocked, server.outgoing.size)
            remote.approve(requests.single().id)
            advance(1.seconds)
            assertEquals("jNQXAC9IVRw", server.outgoing.last { it.name == "nowPlaying" }.fields["videoId"])
        }
    }

    @Test
    fun ac15GetNowPlayingAndGetVolumeAreAnsweredWithoutCommands() = runTest {
        withRemote {
            approveOne()
            hub.register(FakeTarget())
            advance(1.seconds)
            val before = server.outgoing.size
            server.sendCommand("getNowPlaying", emptyMap())
            server.sendCommand("getVolume", emptyMap())
            advance(1.seconds)
            val answers = server.outgoing.drop(before).map { it.name }
            assertEquals(listOf("nowPlaying", "onVolumeChanged"), answers)
            assertEquals(setOf("volume", "muted"), server.outgoing.last().fields.keys)
            assertTrue(commands.isEmpty())
        }
    }

    @Test
    fun ac16OnlyHttpsLoungeRequestsWithoutCredentials() = runTest {
        withRemote {
            server.requests.forEach { request ->
                assertTrue(request.url.startsWith("https://www.youtube.com/api/lounge/"), request.url)
                val headers = request.headers.keys.map { it.lowercase() }
                assertTrue("authorization" !in headers && "cookie" !in headers, "$headers")
            }
        }
        val engine = io.ktor.client.engine.mock.MockEngine { error("must not be reached") }
        val client = createLoungeHttpClient(tv.telvy.core.network.NetworkConfig("Telvy/test"), engine)
        listOf(
            "https://example.com/api/lounge/x",
            "http://www.youtube.com/api/lounge/x",
            "https://www.youtube.com/youtubei/v1/browse",
            "https://www.youtube.com:8443/api/lounge/x",
            "https://www.youtube.com/api/lounge/../../x",
        ).forEach { url ->
            assertTrue(runCatching { client.get(url) }.isFailure, url)
        }
        assertTrue(engine.requestHistory.isEmpty())
    }

    @Test
    fun ac17LinkCodesRefreshWhileCollectedAndAreRateLimited() = runTest {
        withRemote {
            val states = mutableListOf<LinkCodeState>()
            val job = launch { remote.linkCodes().collect { states += it } }
            settle()
            assertIs<LinkCodeState.Loading>(states[0])
            val code = assertIs<LinkCodeState.Code>(states[1])
            assertEquals("123456789012", code.digits)
            assertEquals(1, count("pairing/get_pairing_code"))
            // A second collector within 30 s gets the same code without a request.
            val second = remote.linkCodes().take(2).toList()
            assertEquals(code.digits, (second[1] as LinkCodeState.Code).digits)
            assertEquals(1, count("pairing/get_pairing_code"))
            server.issuedLinkCode = "210987654321"
            advance(4.minutes)
            assertEquals(2, count("pairing/get_pairing_code"))
            assertEquals("210987654321", (states.last() as LinkCodeState.Code).digits)
            job.cancel()
            advance(20.minutes)
            assertEquals(2, count("pairing/get_pairing_code"))
            server.issuedLinkCode = "12345"
            advance(1.minutes)
            val failed = remote.linkCodes().take(2).toList()
            assertEquals(LinkCodeState.Failed(RemoteError.Protocol), failed[1])
        }
    }
}

/** Joins and approves one remote, so that commands flow. */
internal fun RemoteEnv.approveOne(id: String = "phone-1") {
    server.connectRemote(id, "Phone")
    settle()
    val request = requests.single { it.device.id.value == id }
    scope.backgroundScope.launch { check(remote.approve(request.id) == RemoteResult.Ok) }
    settle()
}

internal class FakeTarget(
    initial: RemotePlaybackStatus = RemotePlaybackStatus(
        videoId = VideoId("dQw4w9WgXcQ"),
        state = RemotePlayState.Paused,
        position = 10.seconds,
        duration = 200.seconds,
        buffered = 20.seconds,
        volume = 50,
        muted = false,
    ),
) : RemotePlaybackTarget {
    override val status = MutableStateFlow(initial)
    val calls = mutableListOf<String>()

    fun update(block: (RemotePlaybackStatus) -> RemotePlaybackStatus) {
        status.value = block(status.value)
    }

    override fun play() {
        calls += "play"
    }

    override fun pause() {
        calls += "pause"
    }

    override fun seekTo(position: Duration) {
        calls += "seek"
    }

    override fun setVolume(volume: Float) {
        calls += "volume"
    }

    override fun stop() {
        calls += "stop"
    }
}
