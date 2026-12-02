@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.remote.sender

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.SenderCommand
import tv.telvy.data.remote.api.sender.SenderError
import tv.telvy.data.remote.api.sender.SenderQueue
import tv.telvy.data.remote.api.sender.SenderResult
import tv.telvy.data.remote.api.sender.TvPlayState
import tv.telvy.data.remote.sender.SenderEnv.Companion.CODE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class SenderCommandTest {
    private val a = VideoId("dQw4w9WgXcQ")
    private val b = VideoId("9bZkp7q19f0")
    private val list = PlaylistId("PLsynthetic0123456789")

    private suspend fun SenderEnv.last(command: SenderCommand): Pair<String, Map<String, String>> {
        val before = server.remoteOutgoing.size
        assertEquals(SenderResult.Ok, sender.send(command))
        settle()
        val sent = server.remoteOutgoing.drop(before).single()
        return sent.name to sent.fields
    }

    @Test
    fun senderAcS15EachCommandMapsToExactlyItsLoungeCommand() = runTest {
        withSender {
            connectActive()
            val table: List<Pair<SenderCommand, Pair<String, Map<String, String>>>> = listOf(
                SenderCommand.PlayQueue(listOf(a, b), 1, list, 12.3456.seconds) to (
                    "setPlaylist" to mapOf(
                        "videoId" to b.value,
                        "videoIds" to "${a.value},${b.value}",
                        "currentIndex" to "1",
                        "listId" to list.value,
                        "currentTime" to "12.345",
                    )
                    ),
                SenderCommand.AddToQueue(a) to (
                    "updatePlaylist" to mapOf(
                        "videoIds" to "${a.value},${b.value},${a.value}",
                        "currentIndex" to "1",
                        "listId" to list.value,
                    )
                    ),
                SenderCommand.Play to ("play" to emptyMap()),
                SenderCommand.Pause to ("pause" to emptyMap()),
                SenderCommand.Next to ("next" to emptyMap()),
                SenderCommand.Previous to ("previous" to emptyMap()),
                SenderCommand.Stop to ("stopVideo" to emptyMap()),
                SenderCommand.SeekTo(42.seconds) to ("seekTo" to mapOf("newTime" to "42.000")),
                SenderCommand.SeekTo(500.seconds) to ("seekTo" to mapOf("newTime" to "100.000")),
                SenderCommand.SeekTo((-5).seconds) to ("seekTo" to mapOf("newTime" to "0.000")),
            )
            table.forEach { (command, expected) ->
                advance(1.seconds)
                assertEquals(expected, last(command), command.toString())
            }
            advance(1.seconds)
            sender.send(SenderCommand.SetVolume(30, true))
            advance(1.seconds)
            assertEquals(mapOf("volume" to "30", "muted" to "true"), sent("setVolume").last().fields)
            sender.send(SenderCommand.SetVolume(31, null))
            advance(1.seconds)
            assertEquals(mapOf("volume" to "31"), sent("setVolume").last().fields)
            // PlayQueue without a playlist sends no listId.
            advance(1.seconds)
            assertEquals(
                "setPlaylist" to mapOf(
                    "videoId" to a.value,
                    "videoIds" to a.value,
                    "currentIndex" to "0",
                    "currentTime" to "0.000",
                ),
                last(SenderCommand.PlayQueue(listOf(a), 0, null, Duration.ZERO)),
            )
        }
    }

    /** An invalid video/playlist ID cannot be constructed (`VideoId`/`PlaylistId` validate); the builder re-checks. */
    @Test
    fun senderAcS15InvalidQueuesAreRejectedWithoutARequest() = runTest {
        withSender {
            connectActive()
            val before = server.remoteRequests.size
            listOf(
                SenderCommand.PlayQueue(List(201) { a }, 0, null, Duration.ZERO),
                SenderCommand.PlayQueue(listOf(a), 1, null, Duration.ZERO),
                SenderCommand.PlayQueue(emptyList(), 0, null, Duration.ZERO),
                SenderCommand.PlayQueue(listOf(a), 0, null, (-1).seconds),
                SenderCommand.PlayQueue(listOf(a), 0, null, 24.hours + 1.seconds),
                SenderCommand.SetVolume(101, null),
                SenderCommand.SetVolume(-1, null),
            ).forEach { assertEquals(SenderResult.Failed(SenderError.Protocol), sender.send(it), it.toString()) }
            advance(1.seconds)
            assertEquals(before, server.remoteRequests.size)
        }
    }

    @Test
    fun senderAcS15SeekByUsesElapsedPlayingTimeAndClamps() = runTest {
        withSender {
            connectActive() // playing at 10 s of 100 s
            advance(5.seconds)
            assertEquals("seekTo" to mapOf("newTime" to "25.000"), last(SenderCommand.SeekBy(10.seconds)))
            assertEquals("seekTo" to mapOf("newTime" to "0.000"), last(SenderCommand.SeekBy((-60).seconds)))
            assertEquals("seekTo" to mapOf("newTime" to "100.000"), last(SenderCommand.SeekBy(200.seconds)))
            tvState(time = "50.000", state = "2") // paused: no elapsed time
            advance(20.seconds)
            assertEquals("seekTo" to mapOf("newTime" to "40.000"), last(SenderCommand.SeekBy((-10).seconds)))
        }
    }

    @Test
    fun senderAcS18NoStateFor60sIsNoResponseAndPollsAtMostEvery15s() = runTest {
        withSender {
            screen()
            sender.connectWithCode(CODE)
            assertEquals(1, sent("getNowPlaying").size)
            assertEquals(1, sent("getVolume").size)
            advance(59.seconds)
            assertEquals(ApprovalState.WaitingForTv, connected.approval)
            assertEquals(4, sent("getNowPlaying").size) // 0, 15, 30, 45 s
            advance(2.seconds)
            assertEquals(ApprovalState.NoResponse, connected.approval)
            advance(60.seconds)
            assertEquals(9, sent("getNowPlaying").size)
            val before = server.remoteRequests.size
            listOf(
                SenderCommand.Play,
                SenderCommand.Pause,
                SenderCommand.SetVolume(1, null),
                SenderCommand.Stop
            ).forEach {
                assertEquals(SenderResult.Failed(SenderError.NotConnected), sender.send(it))
            }
            assertEquals(before, server.remoteRequests.size)
            tvState()
            assertEquals(ApprovalState.Active, connected.approval)
            advance(60.seconds)
            assertEquals(9, sent("getNowPlaying").size, "no polling while Active")
        }
    }

    @Test
    fun senderAcS19RateLimits() = runTest {
        withSender {
            connectActive()
            advance(5.seconds)
            var sentPlays = 0
            repeat(50) {
                if (sender.send(SenderCommand.Play) == SenderResult.Ok) sentPlays++
                advance(20.milliseconds)
            }
            settle()
            assertTrue(sentPlays <= 10 + 5, "plays: $sentPlays")
            assertEquals(sentPlays, sent("play").size)
            advance(5.seconds)
            val queues = (1..10).count {
                val ok = sender.send(SenderCommand.PlayQueue(listOf(a), 0, null, Duration.ZERO)) == SenderResult.Ok
                advance(100.milliseconds)
                ok
            }
            assertEquals(3, queues)
            assertEquals(3, sent("setPlaylist").size)
            advance(5.seconds)
            repeat(100) {
                assertEquals(SenderResult.Ok, sender.send(SenderCommand.SetVolume(it, null)))
                advance(10.milliseconds)
            }
            advance(1.seconds)
            val volumes = sent("setVolume")
            assertTrue(volumes.size <= 5, "setVolume: ${volumes.size}")
            assertEquals("99", volumes.last().fields["volume"])
            assertTrue(volumes.dropLast(1).size <= 4)
        }
    }

    @Test
    fun senderAcS20IncomingStateParsing() = runTest {
        withSender {
            connectActive()
            server.screenSend(
                "nowPlaying",
                mapOf(
                    "videoId" to b.value,
                    "currentTime" to "12.500",
                    "duration" to "300.000",
                    "state" to "2",
                    "listId" to "",
                    "currentIndex" to ""
                ),
            )
            server.screenSend("onVolumeChanged", mapOf("volume" to "35", "muted" to "false"))
            server.screenSend("onHasPreviousNextChanged", mapOf("hasPrevious" to "true", "hasNext" to "false"))
            settle()
            val p = checkNotNull(connected.playback)
            assertEquals(b, p.videoId)
            assertEquals(TvPlayState.Paused, p.state)
            assertEquals(12.5.seconds, p.position)
            assertEquals(300.seconds, p.duration)
            assertEquals(35, p.volume)
            assertEquals(false, p.muted)
            assertTrue(p.hasPrevious)
            assertFalse(p.hasNext)
            server.screenSend(
                "onStateChange",
                mapOf("currentTime" to "20.000", "duration" to "300.000", "state" to "1")
            )
            settle()
            assertEquals(TvPlayState.Playing, connected.playback?.state)
            assertEquals(20.seconds, connected.playback?.position)
            // Invalid values are ignored.
            server.screenSend("onStateChange", mapOf("currentTime" to "999999.0", "state" to "7"))
            server.screenSend("onVolumeChanged", mapOf("volume" to "101", "muted" to "false"))
            server.screenSend("onHasPreviousNextChanged", mapOf("hasPrevious" to "yes"))
            settle()
            assertEquals(20.seconds, connected.playback?.position)
            assertEquals(TvPlayState.Unstarted, connected.playback?.state)
            assertEquals(35, connected.playback?.volume)
            assertTrue(connected.playback?.hasPrevious == true)
            server.screenSend("nowPlaying", mapOf("videoId" to "not a video", "currentTime" to "1.000", "state" to "1"))
            settle()
            assertNull(connected.playback?.videoId)
            server.screenSend(
                "nowPlaying",
                mapOf("videoId" to "", "currentTime" to "0.000", "duration" to "0.000", "state" to "0")
            )
            settle()
            assertEquals(TvPlayState.Idle, connected.playback?.state)
            assertNull(connected.playback?.duration)
        }
    }

    @Test
    fun senderAcS20FramingLimitsHoldForThePoll() = runTest {
        withSender {
            connectActive()
            val opens = requests("bc/bind").count { it.query["SID"] == null }
            val big = "[[99,[\"nowPlaying\",{\"videoId\":\"${"a".repeat(70_000)}\"}]]]\n"
            server.sendRawToRemotes("${big.length}\n$big")
            advance(3.seconds)
            assertEquals(opens + 1, requests("bc/bind").count { it.query["SID"] == null }, "the poll was dropped")
            server.sendRawToRemotes("10\n" + "[".repeat(10))
            advance(5.seconds)
            assertEquals(opens + 2, requests("bc/bind").count { it.query["SID"] == null })
        }
    }

    @Test
    fun senderAcS21IncomingMessagesAreDisplayOnly() = runTest {
        withSender {
            connectActive()
            val before = server.remoteRequests.size
            val state = this.state
            val ignored = sender.ignoredMessages
            server.screenSend("setPlaylist", mapOf("videoId" to b.value, "videoIds" to b.value, "currentIndex" to "0"))
            server.screenSend("remoteConnected", mapOf("id" to "OTHERMEMBERIDSYNTH", "name" to "Other Member Phone"))
            server.screenSend("autoplayUpNext", mapOf("videoId" to b.value))
            server.screenSend("openUrl", mapOf("url" to "https://example.com/"))
            server.screenSend(
                "loungeStatus",
                mapOf(
                    "devices" to """[{"type":"LOUNGE_SCREEN","id":"screen","name":"TV"},""" +
                        """{"type":"REMOTE_CONTROL","id":"OTHERMEMBERIDSYNTH","name":"Other Member Phone"}]""",
                ),
            )
            settle()
            assertEquals(state, this.state)
            assertEquals(ignored + 4, sender.ignoredMessages)
            assertEquals(before, server.remoteRequests.size, "nothing was sent in response")
            val text = this.state.toString() + sender.savedScreens.value + storageText() +
                logs.entries.joinToString { it.message }
            listOf("OTHERMEMBERIDSYNTH", "Other Member Phone", "example.com").forEach { assertFalse(it in text, it) }
        }
    }

    @Test
    fun senderAcS22ScreenPresence() = runTest {
        withSender {
            connectActive()
            server.screenSend("loungeScreenDisconnected", emptyMap())
            settle()
            assertFalse(connected.screenOnline)
            assertEquals(SenderResult.Failed(SenderError.NotConnected), sender.send(SenderCommand.Play))
            server.setScreenOnline(true)
            settle()
            assertTrue(connected.screenOnline)
            assertEquals(SenderResult.Ok, sender.send(SenderCommand.Play))
            server.screenSend("loungeStatus", mapOf("devices" to """[{"type":"REMOTE_CONTROL","id":"x","name":"y"}]"""))
            settle()
            assertFalse(connected.screenOnline)
            assertEquals(SenderResult.Failed(SenderError.NotConnected), sender.send(SenderCommand.Pause))
        }
    }

    @Test
    fun senderQueueFollowsTheTvAndIsClearedOnReset() = runTest {
        withSender {
            connectActive()
            sender.send(SenderCommand.PlayQueue(listOf(a, b), 0, list, Duration.ZERO))
            settle()
            tvState(videoId = b.value)
            assertEquals(SenderQueue(listOf(a, b), 1, list), connected.queue)
            tvState(videoId = "aaaaaaaaaaa")
            assertEquals(1, connected.queue?.currentIndex, "a video outside the queue keeps the queue")
            launch { resets.emit(Unit) }
            settle()
            assertNull(connected.queue)
            advance(2.seconds)
            // AddToQueue without a queue is a PlayQueue of one.
            assertEquals("setPlaylist", last(SenderCommand.AddToQueue(a)).first)
        }
    }

    private suspend fun SenderEnv.storageText(): String =
        storage.get(SenderStore.KEY)?.decodeToString().orEmpty()
}
