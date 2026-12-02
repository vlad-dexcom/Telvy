// Developer-only task against the real Lounge; it needs real dispatchers and real time.
@file:Suppress("InjectDispatcher")
@file:OptIn(InternalAPI::class)

package tv.telvy.data.remote.sender

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume
import tv.telvy.core.model.VideoId
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.data.remote.DefaultRemoteControl
import tv.telvy.data.remote.DefaultRemotePlaybackHub
import tv.telvy.data.remote.MapSettings
import tv.telvy.data.remote.RealDispatchers
import tv.telvy.data.remote.RemoteDiscovery
import tv.telvy.data.remote.RemotePlatform
import tv.telvy.data.remote.TestVisibility
import tv.telvy.data.remote.api.LinkCodeState
import tv.telvy.data.remote.api.RemoteCommand
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.SenderCommand
import tv.telvy.data.remote.api.sender.SenderResult
import tv.telvy.data.remote.api.sender.SenderState
import tv.telvy.data.remote.createLoungeHttpClient
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/**
 * `./gradlew :data:remote:recordSenderFixtures` (never part of `check`, remote-sender §3.3/§3.10): a throw-away
 * Telvy Desktop screen identity (a real [DefaultRemoteControl]) and the PR-S1 sender on the real
 * `www.youtube.com/api/lounge`: code pairing, approval on the screen, commands, disconnect. Writes the sender side's
 * raw responses as fixtures with every identifier replaced and chunk lengths recomputed; review before committing.
 */
class SenderFixtureRecordingTest {
    private class Exchange(val method: String, val path: String, val query: String, val status: Int, val body: String)

    /** Passes everything to [real] and copies every response body as it streams. */
    private class TeeEngine(
        private val real: HttpClientEngine,
        private val record: (Exchange) -> Unit
    ) : HttpClientEngine {
        override val dispatcher get() = real.dispatcher
        override val config get() = real.config
        override val supportedCapabilities get() = real.supportedCapabilities
        override val coroutineContext get() = real.coroutineContext

        override suspend fun execute(data: HttpRequestData): HttpResponseData {
            val response = real.execute(data)
            val body = response.body as? ByteReadChannel ?: return response
            val out = ByteChannel(autoFlush = true)
            CoroutineScope(Dispatchers.IO).launch {
                val text = StringBuilder()
                val buffer = ByteArray(8192)
                try {
                    while (true) {
                        val n = body.readAvailable(buffer, 0, buffer.size)
                        if (n == -1) break
                        text.append(String(buffer, 0, n, Charsets.UTF_8))
                        out.writeFully(buffer, 0, n)
                    }
                } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") _: Exception) {
                    // The client cancelled a long poll: what was read is the recording.
                } finally {
                    out.flushAndClose()
                    val path = data.url.encodedPath.removePrefix("/api/lounge/")
                    record(
                        Exchange(
                            data.method.value,
                            path,
                            data.url.encodedQuery,
                            response.statusCode.value,
                            text.toString()
                        )
                    )
                }
            }
            return HttpResponseData(
                response.statusCode,
                response.requestTime,
                response.headers,
                response.version,
                out,
                response.callContext
            )
        }

        override fun close() = real.close()
    }

    @Test
    @Suppress("LongMethod")
    fun recordSenderSide() {
        Assume.assumeTrue("recordSenderFixtures only", System.getProperty("telvy.recordSenderFixtures") == "true")
        val dir = File(checkNotNull(System.getProperty("telvy.fixtureDir")))
        val config = NetworkConfig(userAgent = "Mozilla/5.0", maxRetries = 0)
        val base = createHttpClient(config)
        val senderLog = CopyOnWriteArrayList<Exchange>()
        val screenLog = CopyOnWriteArrayList<Exchange>()
        val screenClient = createLoungeHttpClient(config, TeeEngine(base.engine) { screenLog += it })
        val senderClient = createLoungeHttpClient(config, TeeEngine(base.engine) { senderLog += it })
        val hub = DefaultRemotePlaybackHub()
        val received = CopyOnWriteArrayList<RemoteCommand>()
        val screenStorage = InMemorySecureStorage()
        val receiver = DefaultRemoteControl(
            settings = MapSettings(
                mapOf(AppSettings.RemoteControlEnabled to true, AppSettings.RemoteDiscoveryEnabled to false)
            ),
            secureStorage = screenStorage,
            visibility = TestVisibility(true),
            hub = hub,
            httpClient = screenClient,
            discovery = RemoteDiscovery.None,
            platform = RemotePlatform(true, "Telvy (macOS)"),
            dispatchers = RealDispatchers,
        )
        val sender = DefaultRemoteSender(
            secureStorage = InMemorySecureStorage(),
            keepAlive = TestKeepAlive(true),
            httpClient = senderClient,
            discovery = SenderDiscovery.None,
            dispatchers = RealDispatchers,
        )
        runBlocking(Dispatchers.IO) {
            val collector = launch { hub.commands.collect { received += it } }
            withTimeout(60.seconds) {
                receiver.state.first {
                    it is tv.telvy.data.remote.api.RemoteControlState.Running &&
                        it.lounge == tv.telvy.data.remote.api.LoungeStatus.Connected
                }
                val code = receiver.linkCodes().filterIsInstance<LinkCodeState.Code>().first().digits
                // Let the screen's own session settle first (its unblock-time nowPlaying, see the README).
                delay(PAIR_DELAY)
                assertEquals(SenderResult.Ok, sender.connectWithCode(code))
                val request = receiver.pairingRequests.first { it.isNotEmpty() }.single()
                println("Prompt shows: ${request.device.name} (${request.device.kind})")
                delay(2.seconds)
                println("Sender before approval: ${(sender.state.value as? SenderState.Connected)?.approval}")
                receiver.approve(request.id)
                sender.state.first { it is SenderState.Connected && it.approval == ApprovalState.Active }
                listOf(
                    SenderCommand.PlayQueue(listOf(VideoId("dQw4w9WgXcQ")), 0, null, 12.seconds),
                    SenderCommand.Pause,
                    SenderCommand.SeekTo(30.seconds),
                    SenderCommand.SetVolume(40, false),
                    SenderCommand.Stop,
                ).forEach {
                    println("send $it -> ${sender.send(it)}")
                    delay(1.5.seconds)
                }
                delay(3.seconds)
                sender.disconnect()
                delay(3.seconds)
            }
            println("Receiver got: $received")
            collector.cancel()
        }
        sender.close()
        receiver.close()
        writeFixtures(dir, senderLog, screenLog)
    }

    private companion object {
        val PAIR_DELAY = (System.getProperty("telvy.pairDelaySeconds")?.toIntOrNull() ?: 3).seconds
    }

    @Suppress("CyclomaticComplexMethod")
    private fun writeFixtures(dir: File, senderLog: List<Exchange>, screenLog: List<Exchange>) {
        val all = senderLog + screenLog
        val secrets = LinkedHashMap<String, String>()
        fun secret(value: String?, label: String) {
            if (value != null && value.length >= 4 && value !in secrets) {
                secrets[value] = "${label}SYNTH${secrets.size + 1}"
            }
        }
        val keyed = Regex(
            """"(screenId|loungeToken|deviceId|id|localChannelEncryptionKey|""" +
                """queueId|ownerObfuscatedGaiaId|cachedSessionState)"\s*:\s*"([^"\\]+)""""
        )
        val escaped = Regex(
            """\\"(screenId|loungeToken|deviceId|id|localChannelEncryptionKey)\\"\s*:\s*\\"([^"\\]+)\\""""
        )
        val session = Regex("""\["(c|S)","([^"]+)"""")
        all.forEach { e ->
            Regex(
                "(?:^|&)(SID|gsessionid|loungeIdToken|id)=([^&]+)"
            ).findAll(e.query).forEach { secret(it.groupValues[2], it.groupValues[1]) }
            keyed.findAll(e.body).forEach { secret(it.groupValues[2], it.groupValues[1]) }
            escaped.findAll(e.body).forEach { secret(it.groupValues[2], it.groupValues[1]) }
            session.findAll(e.body).forEach { secret(it.groupValues[2], it.groupValues[1]) }
        }
        fun scrub(text: String): String = secrets.entries.sortedByDescending { it.key.length }
            .fold(text) { acc, (value, synthetic) -> acc.replace(value, synthetic) }

        @Suppress("UnreachableCode")
        fun reframe(raw: String): String {
            val bytes = raw.toByteArray(Charsets.UTF_8)
            val out = StringBuilder()
            var offset = 0
            while (offset < bytes.size) {
                var newline = offset
                while (newline < bytes.size && bytes[newline] != '\n'.code.toByte()) newline++
                val line = String(bytes, offset, newline - offset, Charsets.UTF_8).trim()
                val length = line.toIntOrNull() ?: break
                val start = newline + 1
                val end = minOf(bytes.size, start + length)
                val chunk = scrub(String(bytes, start, end - start, Charsets.UTF_8))
                out.append(chunk.toByteArray(Charsets.UTF_8).size).append('\n').append(chunk)
                offset = end
            }
            return out.toString()
        }
        fun firstBody(log: List<Exchange>, predicate: (Exchange) -> Boolean) = log.firstOrNull(predicate)?.body
        val lounge = File(dir, "lounge").also { it.mkdirs() }
        firstBody(
            senderLog
        ) { it.path == "pairing/get_screen" }?.let {
            File(
                lounge,
                "sender-get-screen.json"
            ).writeText(scrub(it) + "\n")
        }
        firstBody(senderLog) { it.path == "bc/bind" && it.method == "POST" && "SID=" !in it.query }
            ?.let { File(lounge, "sender-bind-open.txt").writeText(reframe(it)) }
        senderLog.filter { it.path == "bc/bind" && it.method == "GET" }.maxByOrNull { it.body.length }
            ?.let { File(lounge, "sender-poll.txt").writeText(reframe(it.body)) }
        screenLog.filter { it.path == "bc/bind" && it.method == "GET" }.maxByOrNull { it.body.length }
            ?.let { File(lounge, "sender-seen-by-screen.txt").writeText(reframe(it.body)) }
        val summary = senderLog.joinToString("\n") { e ->
            val params = Regex("(?:^|&)([^=&]+)=").findAll(e.query).map { it.groupValues[1] }.joinToString(",")
            "${e.method} ${e.path} [$params] -> ${e.status} (${e.body.length} bytes)"
        }
        println("Sender requests:\n$summary")
        println("Secrets replaced: ${secrets.size}")
    }
}
