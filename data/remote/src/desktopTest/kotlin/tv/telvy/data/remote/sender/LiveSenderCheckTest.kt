// Developer-only manual check against a real TV (remote-sender §4.6); real dispatchers and real time.
@file:Suppress("InjectDispatcher")

package tv.telvy.data.remote.sender

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assume
import tv.telvy.core.model.VideoId
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.data.remote.RealDispatchers
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.SenderCommand
import tv.telvy.data.remote.api.sender.SenderState
import tv.telvy.data.remote.createLoungeHttpClient
import kotlin.test.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * `./gradlew :data:remote:liveSenderCheck -PlinkCode=<12 digits>` (never part of `check`): the PR-S1 sender pairs with
 * a real Telvy TV (e.g. a TV emulator with "Allow control from phone" on) by its link code, waits up to 3 min for the
 * TV prompt to be answered, then sends a few commands. Prints only states and results (no identifiers).
 */
class LiveSenderCheckTest {
    @Test
    fun liveSenderCheck() {
        val code = System.getProperty("telvy.linkCode").orEmpty()
        Assume.assumeTrue("liveSenderCheck only", code.isNotEmpty())
        val sender = DefaultRemoteSender(
            secureStorage = InMemorySecureStorage(),
            keepAlive = TestKeepAlive(true),
            httpClient = createLoungeHttpClient(NetworkConfig(userAgent = "Telvy", maxRetries = 0)),
            discovery = SenderDiscovery.None,
            dispatchers = RealDispatchers,
        )
        runBlocking(Dispatchers.IO) {
            val printer = launch { sender.state.collect { println("STATE ${describe(it)}") } }
            println("CONNECT ${sender.connectWithCode(code)}")
            val active = withTimeoutOrNull(3.minutes) {
                sender.state.first {
                    it is SenderState.Connected && it.approval == ApprovalState.Active || it is SenderState.Lost
                }
            }
            if (active is SenderState.Connected) {
                listOf(
                    SenderCommand.PlayQueue(listOf(VideoId("jNQXAC9IVRw")), 0, null, 3.seconds),
                    SenderCommand.Pause,
                    SenderCommand.Play,
                    SenderCommand.SeekBy(10.seconds),
                    SenderCommand.SetVolume(30, false),
                ).forEach {
                    delay(6.seconds)
                    println("SEND $it -> ${sender.send(it)}")
                }
                delay(6.seconds)
                println("TAKEBACK ${sender.takeBack(tv.telvy.data.remote.api.sender.TvAfterTakeBack.Stop)}")
                delay(3.seconds)
            } else {
                // Deny path: wait for the offline rule (10 min) when the TV rotated its identity.
                withTimeoutOrNull(12.minutes) { sender.state.first { it is SenderState.Lost } }
            }
            sender.disconnect()
            printer.cancel()
        }
        sender.close()
    }

    private fun describe(state: SenderState): String = when (state) {
        is SenderState.Connected ->
            "Connected(approval=${state.approval}, screenOnline=${state.screenOnline}, " +
                "playing=${state.playback?.videoId?.value}/${state.playback?.state}/${state.playback?.position})"
        else -> state.toString()
    }
}
