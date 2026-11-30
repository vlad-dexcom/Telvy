@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.remote

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import tv.telvy.core.common.LogLevel
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.data.remote.api.RemoteCommand
import tv.telvy.data.remote.api.RemoteQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class CommandValidationTest {
    private val ids = listOf("dQw4w9WgXcQ", "jNQXAC9IVRw", "9bZkp7q19f0")

    private fun map(name: String, args: Map<String, String>? = null, queue: RemoteQueue? = null): Inbound {
        val payload = args?.let { listOf(JsonObject(it.mapValues { (_, v) -> JsonPrimitive(v) })) }.orEmpty()
        return LoungeCommands.map(LoungeMessage(1, name, payload), queue)
    }

    private fun command(name: String, args: Map<String, String>? = null) =
        (map(name, args) as? Inbound.Command)?.command

    @Test
    fun ac18SetPlaylistEmitsOnePlayQueueAndDropsCttAndParams() {
        val args = mapOf(
            "videoId" to ids[1],
            "videoIds" to ids.joinToString(","),
            "currentIndex" to "1",
            "listId" to "PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG",
            "currentTime" to "12.5",
            "ctt" to "CTTSECRETSYNTH",
            "params" to "PARAMSSECRET",
            "playerParams" to "PLAYERPARAMSSECRET",
            "audioOnly" to "true",
        )
        listOf("setPlaylist", "setVideo").forEach { name ->
            val play = assertIs<RemoteCommand.PlayQueue>(command(name, args))
            assertEquals(ids.map(::VideoId), play.queue.videoIds)
            assertEquals(1, play.queue.currentIndex)
            assertEquals(PlaylistId("PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG"), play.queue.playlistId)
            assertEquals(12.5.seconds, play.start)
            val text = "$play ${play.queue.videoIds} ${play.queue.playlistId}"
            listOf("CTTSECRETSYNTH", "PARAMSSECRET", "PLAYERPARAMSSECRET").forEach { assertTrue(it !in text) }
        }
        // V3: without currentIndex the index of videoId is used, else 0.
        val noIndex = assertIs<RemoteCommand.PlayQueue>(command("setPlaylist", args - "currentIndex"))
        assertEquals(1, noIndex.queue.currentIndex)
        val single = assertIs<RemoteCommand.PlayQueue>(command("setVideo", mapOf("videoId" to ids[2])))
        assertEquals(listOf(VideoId(ids[2])), single.queue.videoIds)
    }

    @Test
    fun ac19InvalidQueuesTimesAndListIdsAreRejected() {
        val base = mapOf("videoIds" to ids.joinToString(","), "currentIndex" to "0")
        listOf(
            base + ("videoIds" to "dQw4w9WgXcQ,bad id!"),
            base + ("videoIds" to List(201) { ids[0] }.joinToString(",")),
            base + ("currentIndex" to "3"),
            base + ("currentIndex" to "-1"),
            base + ("currentIndex" to "x"),
            base + ("currentTime" to "-1"),
            base + ("currentTime" to "NaN"),
            base + ("currentTime" to "Infinity"),
            base + ("currentTime" to "86400.5"),
            base + ("currentTime" to "1e3"),
            base + ("videoId" to "not-valid"),
        ).forEach { args -> assertIs<Inbound.Rejected>(map("setPlaylist", args), "$args") }
        val full = command("setPlaylist", base + ("videoIds" to List(200) { ids[0] }.joinToString(",")))
        assertEquals(200, assertIs<RemoteCommand.PlayQueue>(full).queue.videoIds.size)
        assertIs<RemoteCommand.PlayQueue>(command("setPlaylist", base + ("currentTime" to "86400")))
        val invalidList = assertIs<RemoteCommand.PlayQueue>(command("setPlaylist", base + ("listId" to "bad list!")))
        assertNull(invalidList.queue.playlistId)
    }

    @Test
    fun ac20SeekToAndSetVolumeAreValidated() {
        assertEquals(RemoteCommand.SeekTo(42.25.seconds), command("seekTo", mapOf("newTime" to "42.25")))
        listOf("-1", "x", "86401", "", "1e2").forEach {
            assertIs<Inbound.Rejected>(map("seekTo", mapOf("newTime" to it)), it)
        }
        assertIs<Inbound.Rejected>(map("seekTo"))
        assertEquals(RemoteCommand.SetVolume(0, true), command("setVolume", mapOf("volume" to "0", "muted" to "true")))
        val loud = command("setVolume", mapOf("volume" to "100", "muted" to "false"))
        assertEquals(RemoteCommand.SetVolume(100, false), loud)
        assertEquals(RemoteCommand.SetVolume(40, null), command("setVolume", mapOf("volume" to "40")))
        listOf(
            mapOf("volume" to "101"),
            mapOf("volume" to "-1"),
            mapOf("volume" to "loud"),
            mapOf("volume" to "40", "muted" to "yes"),
        ).forEach { assertIs<Inbound.Rejected>(map("setVolume", it), "$it") }
    }

    @Test
    fun ac21SimpleCommandsAndUpdatePlaylistMap() {
        assertEquals(RemoteCommand.Play, command("play"))
        assertEquals(RemoteCommand.Pause, command("pause"))
        assertEquals(RemoteCommand.Next, command("next"))
        assertEquals(RemoteCommand.Previous, command("previous"))
        assertEquals(RemoteCommand.Stop, command("stopVideo"))
        // Arguments of argument-less commands are not read.
        assertEquals(RemoteCommand.Play, command("play", mapOf("anything" to "x")))
        val current = RemoteQueue.of(ids.map(::VideoId), 2, null)
        val update = map("updatePlaylist", mapOf("videoIds" to "${ids[2]},${ids[0]}"), current)
        val queue = assertIs<RemoteCommand.UpdateQueue>((update as Inbound.Command).command).queue
        assertEquals(VideoId(ids[2]), queue.current)
        // The current video is not in the new list: the queue is replaced, playback continues.
        val replaced = map("updatePlaylist", mapOf("videoIds" to ids[0]), current)
        val replacedQueue = assertIs<RemoteCommand.UpdateQueue>(assertIs<Inbound.Command>(replaced).command).queue
        assertEquals(VideoId(ids[0]), replacedQueue.current)
    }

    @Test
    fun ac22NonAllowListedCommandsAreIgnoredCountedAndLoggedByNameOnly() = runTest {
        withRemote {
            approveOne()
            listOf(
                "dpadCommand",
                "voiceCommand",
                "setSubtitlesTrack",
                "setAudioTrack",
                "setAutoplayMode",
                "switchAccount",
                "signOut",
                "openUrl",
            )
                .forEach { server.sendCommand(it, mapOf("key" to "SECRETARG", "url" to "https://evil.example")) }
            server.sendCommand("weird name\nwith=token", emptyMap())
            settle()
            assertTrue(commands.isEmpty())
            assertEquals(9, remote.ignoredCommands)
            val debug = logs.entries.filter { it.level == LogLevel.Debug && "Ignored" in it.message }
            assertEquals(9, debug.size)
            assertTrue(debug.none { "SECRETARG" in it.message || "evil" in it.message || "token" in it.message })
            assertTrue(debug.any { it.message.endsWith("dpadCommand") })
            assertTrue(debug.any { it.message.endsWith("<invalid>") })
        }
    }

    @Test
    fun ac24CommandsAreRateLimitedAndDropsAreCountedNotLogged() = runTest {
        withRemote {
            approveOne()
            val logged = logs.entries.size
            // 50 plays spread over one second: at most the burst (20) + 10/s.
            repeat(50) {
                server.sendCommand("play", emptyMap())
                advance(20.milliseconds)
            }
            assertTrue(commands.size in 20..30, "emitted ${commands.size}")
            assertEquals(50 - commands.size, remote.droppedCommands)
            commands.clear()
            advance(5.seconds)
            repeat(10) {
                server.sendCommand("setPlaylist", mapOf("videoId" to ids[0]))
                advance(100.milliseconds)
            }
            assertTrue(commands.size <= 3 + 1, "emitted ${commands.size}")
            assertTrue(commands.size >= 3)
            assertEquals(logged, logs.entries.size)
        }
    }

    @Test
    fun ac25DeviceNamesAreSanitized() {
        val evil = "\u202EevilName\u200B\u0007\u0000 " + "a".repeat(100)
        val clean = sanitizeDeviceName(evil)
        assertEquals("evilName " + "a".repeat(31), clean)
        assertEquals(40, clean.length)
        assertEquals("", sanitizeDeviceName("\u202E\u200B\u0007\u2066\uFEFF \t"))
        // NFC: e + combining acute becomes one code point.
        assertEquals("\u00E9", sanitizeDeviceName("e\u0301"))
        // Code points, not UTF-16 units: 41 emoji become 40.
        assertEquals(40, sanitizeDeviceName("\uD83D\uDE00".repeat(41)).codePointCount())
    }

    private fun String.codePointCount(): Int = count { !it.isLowSurrogate() }
}
