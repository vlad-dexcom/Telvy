@file:Suppress("InjectDispatcher")
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, LoopbackForTestsOnly::class)

package tv.telvy.data.remote.sender

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import tv.telvy.data.remote.LanInterfaces
import tv.telvy.data.remote.LoopbackForTestsOnly
import tv.telvy.data.remote.RealDispatchers
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.DiscoveryState
import tv.telvy.data.remote.api.sender.SenderCommand
import tv.telvy.data.remote.api.sender.SenderResult
import tv.telvy.data.remote.testing.FakeDialScreen
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/** AC-S16 (static allow-list), AC-S28 (no secrets in logs), AC-S29 (boundaries). */
class SenderBoundariesTest {
    private val senderSources = listOf("commonMain", "jvmCommonMain")
        .map { File("src/$it/kotlin/tv/telvy/data/remote/sender") }
        .filter { it.isDirectory }
        .flatMap { dir -> dir.walkTopDown().filter { it.extension == "kt" }.toList() }

    @Test
    fun senderAcS16OnlyAllowListedCommandsExist() {
        assertTrue(senderSources.size >= 8, "found ${senderSources.size} files")
        val allowed = setOf(
            "setPlaylist", "updatePlaylist", "play", "pause", "next", "previous", "stopVideo", "seekTo", "setVolume",
            "getNowPlaying", "getVolume",
        )
        val constructions = senderSources.flatMap { file ->
            Regex(
                """OutgoingMessage\(\s*("[^"]*"|[^"\s,)]+)"""
            ).findAll(file.readText()).map { file.name to it.groupValues[1] }
        }
        // Outgoing messages are built only by the builder, each with a literal name from the allow-list.
        constructions.forEach { (file, name) ->
            assertEquals("SenderCommandBuilder.kt", file, "OutgoingMessage built in $file")
            assertTrue(name.startsWith('"') && name.trim('"') in allowed, "not allow-listed: $name")
        }
        assertEquals(allowed, constructions.map { it.second.trim('"') }.toSet())
        val forbidden = listOf(
            "\"ctt\"", "\"params\"", "\"playerParams\"", "\"dpadCommand\"", "\"voiceCommand\"", "\"audioOnly\"",
            "\"setSubtitlesTrack\"", "\"setAudioTrack\"", "\"setAutoplayMode\"", "\"skipAd\"",
            "prioritizeMobileSenderPlaybackStateOnConnection", "\"approve", "\"deviceContext\"", "\"magnaKey\"",
        )
        senderSources.forEach { file ->
            val text = file.readText()
            forbidden.forEach { assertFalse(it in text, "${file.name} contains $it") }
        }
        // No API takes a command name: the public surface sends typed commands only.
        val api = File("../remote-api/src/commonMain/kotlin/tv/telvy/data/remote/api/sender/RemoteSender.kt").readText()
        assertTrue("fun send(command: SenderCommand)" in api)
        assertFalse(Regex("""fun \w+\([^)]*name: String""").containsMatchIn(api))
        val builder = senderSources.single { it.name == "SenderCommandBuilder.kt" }.readText()
        assertFalse(Regex("""fun \w+\([^)]*name: String""").containsMatchIn(builder))
    }

    @Test
    fun senderAcS29SenderCodeHasNoAccountCookieOrSettingsAccess() {
        senderSources.forEach { file ->
            val text = file.readText()
            listOf(
                "AuthRepository", "tv.telvy.data.auth", "tv.telvy.data.updater", "tv.telvy.data.youtube",
                "HttpCookies", "CookiesStorage", "import tv.telvy.data.auth", "tv.telvy.core.settings", ".edit {",
                "settings.set(",
            ).forEach { assertFalse(it in text, "${file.name} references $it") }
        }
        val script = File("build.gradle.kts").readText()
        listOf("projects.data.youtube", "projects.data.auth", "projects.data.updater")
            .forEach { assertFalse(it in script, "data/remote must not depend on $it") }
    }

    @Test
    @Suppress("LongMethod")
    fun senderAcS28ScriptedSessionLogsNoSecrets() = runTest {
        val tv = FakeDialScreen(friendlyName = "Kitchen TV Secret Name")
        val discovery = DialDiscovery(
            RealDispatchers,
            LanInterfaces.loopbackForTests(),
            kotlinx.coroutines.flow.emptyFlow(),
            null,
            Clock.System,
            Random,
            30.seconds,
        )
        val codes = mutableListOf<String>()
        try {
            withSender(SenderEnv(this, discovery = discovery)) {
                tv.launch = { request ->
                    val code = request.body.substringAfter("pairingCode=").substringBefore('&')
                    codes += code
                    server.registerScreenForPairingCode(SenderEnv.SCREEN_ID, code, "Kitchen TV Secret Name")
                    FakeDialScreen.response(201, "")
                }
                val screen = withContext(Dispatchers.Default) {
                    withTimeout(15.seconds) {
                        (
                            discovery.discover().first {
                                it is DiscoveryState.Found && it.screens.isNotEmpty()
                            } as DiscoveryState.Found
                            ).screens.single()
                    }
                }
                val spinner = backgroundScope.launch(dispatcher) { while (isActive) yield() }
                assertEquals(SenderResult.Ok, sender.connect(screen))
                spinner.cancel()
                settle()
                server.screenSend(
                    "loungeStatus",
                    mapOf(
                        "devices" to
                            """[{"type":"LOUNGE_SCREEN","id":"SCREENDEVICESYNTH","name":"Kitchen TV Secret Name"},""" +
                            """{"type":"REMOTE_CONTROL","id":"OTHERIDSYNTH77","name":"Other Phone Secret"}]"""
                    ),
                )
                server.screenSend("remoteConnected", mapOf("id" to "OTHERIDSYNTH77", "name" to "Other Phone Secret"))
                tvState()
                assertEquals(ApprovalState.Active, connected.approval)
                listOf(SenderCommand.Play, SenderCommand.Pause, SenderCommand.SeekTo(5.seconds)).forEach {
                    sender.send(it)
                    advance(1.seconds)
                }
                server.expireRemoteSessions()
                advance(5.seconds)
                server.failNextRemote(500)
                server.endRemotePolls()
                advance(5.seconds)
                sender.forget(sender.savedScreens.value.single().id)
                settle()

                val bind = requests("bc/bind")
                val secrets = buildList {
                    add(SenderEnv.SCREEN_ID)
                    addAll(codes)
                    bind.forEach { r ->
                        listOf("loungeIdToken", "id", "SID", "gsessionid").forEach { k -> r.query[k]?.let(::add) }
                    }
                    add("Kitchen TV Secret Name")
                    add("OTHERIDSYNTH77")
                    add("Other Phone Secret")
                    add("SCREENDEVICESYNTH")
                }.filter { it.length >= 6 }
                assertTrue(codes.isNotEmpty() && bind.isNotEmpty())
                val text = logs.entries.joinToString("\n") { "${it.tag} ${it.message} ${it.throwable}" }
                assertTrue(logs.entries.any { it.tag == "RemoteSender" }, "the session was logged at all")
                secrets.forEach { assertFalse(it in text, "log contains a secret") }
                assertFalse(
                    Regex("""\b\d{1,3}(\.\d{1,3}){3}\b""").containsMatchIn(text),
                    "log contains an IPv4 address"
                )
            }
        } finally {
            tv.close()
        }
    }
}
