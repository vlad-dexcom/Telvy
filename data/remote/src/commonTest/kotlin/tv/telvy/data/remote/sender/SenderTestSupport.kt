@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.remote.sender

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.security.SecureStorage
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.core.testing.TestDispatcherProvider
import tv.telvy.data.remote.RemoteEnv
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.SenderKeepAlive
import tv.telvy.data.remote.api.sender.SenderState
import tv.telvy.data.remote.createLoungeHttpClient
import tv.telvy.data.remote.testing.FakeLoungeServer
import tv.telvy.data.remote.testing.OutgoingMessage
import tv.telvy.data.remote.testing.RecordedLoungeRequest
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

class TestKeepAlive(active: Boolean = true) : SenderKeepAlive {
    override val active: MutableStateFlow<Boolean> = MutableStateFlow(active)
}

/**
 * A [DefaultRemoteSender] on the remote side of a [FakeLoungeServer], in the virtual time of [scope]. With [receiver],
 * the sender shares that receiver's server, clock and dispatcher (receiver round trips, AC-S17).
 */
class SenderEnv(
    val scope: TestScope,
    val receiver: RemoteEnv? = null,
    val storage: SecureStorage = InMemorySecureStorage(),
    val discovery: SenderDiscovery = SenderDiscovery.None,
) {
    val dispatcher = receiver?.dispatcher ?: StandardTestDispatcher(scope.testScheduler)
    val clock: Clock = receiver?.clock ?: object : Clock {
        override fun now(): Instant =
            Instant.fromEpochMilliseconds(RemoteEnv.EPOCH_MS + scope.testScheduler.currentTime)
    }
    val logs: RecordingLogSink = receiver?.logs ?: RecordingLogSink().also {
        Log.sink = it
        Log.minLevel = LogLevel.Debug
    }
    val server: FakeLoungeServer = receiver?.server ?: FakeLoungeServer(clock, dispatcher)
    val keepAlive = TestKeepAlive()
    val resets = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val client = createLoungeHttpClient(NetworkConfig(userAgent = "Telvy/test", maxRetries = 0), server.remoteEngine)
    private var created: DefaultRemoteSender? = null

    val sender: DefaultRemoteSender get() = checkNotNull(created) { "call start()" }

    fun start(): DefaultRemoteSender {
        created?.close()
        created = DefaultRemoteSender(
            secureStorage = storage,
            keepAlive = keepAlive,
            httpClient = client,
            discovery = discovery,
            dispatchers = TestDispatcherProvider(dispatcher),
            clock = clock,
            random = Random(SEED),
            resets = resets,
        )
        settle()
        return sender
    }

    fun stop() {
        created?.close()
        created = null
        settle()
    }

    fun settle() {
        repeat(SETTLE_ROUNDS) { scope.runCurrent() }
    }

    fun advance(duration: Duration) {
        scope.advanceTimeBy(duration)
        settle()
    }

    val state: SenderState get() = sender.state.value
    val connected: SenderState.Connected get() = state as SenderState.Connected

    /** A screen the fake Lounge resolves for [code] (what the TV's `register_pairing_code` does). */
    fun screen(code: String = CODE, screenId: String = SCREEN_ID, name: String? = null) {
        server.registerScreenForPairingCode(screenId, code, name)
    }

    fun requests(path: String): List<RecordedLoungeRequest> = server.remoteRequests.filter { it.path == path }

    fun sent(name: String): List<OutgoingMessage> = server.remoteOutgoing.filter { it.name == name }

    /** The TV reports a playing video (as a Telvy TV does after approval). */
    fun tvState(
        videoId: String = "dQw4w9WgXcQ",
        time: String = "10.000",
        duration: String = "100.000",
        state: String = "1",
    ) {
        server.screenSend(
            "nowPlaying",
            mapOf("videoId" to videoId, "currentTime" to time, "duration" to duration, "state" to state)
        )
        settle()
    }

    /** Pairs with [CODE] and makes the connection Active. */
    suspend fun connectActive(remember: Boolean = true) {
        screen()
        sender.connectWithCode(CODE, remember)
        settle()
        tvState()
        check(connected.approval == ApprovalState.Active)
    }

    companion object {
        const val CODE = "123456789012"
        const val SCREEN_ID = "synthscreenSENDER0001xyz"
        const val SEED = 11
        const val SETTLE_ROUNDS = 8
    }
}

/** Runs [block] with a started sender and always closes it. */
suspend fun TestScope.withSender(
    env: SenderEnv = SenderEnv(this),
    block: suspend SenderEnv.() -> Unit,
) {
    env.start()
    try {
        env.block()
    } finally {
        env.stop()
        Log.minLevel = LogLevel.Warn
    }
}
