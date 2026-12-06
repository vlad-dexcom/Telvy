@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.app

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.LogSink
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.core.testing.TestDispatcherProvider
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.LostReason
import tv.telvy.data.remote.api.sender.ScreenInfo
import tv.telvy.data.remote.api.sender.ScreenKind
import tv.telvy.data.remote.api.sender.SenderState
import tv.telvy.data.remote.api.sender.TvPlayState
import tv.telvy.data.remote.api.sender.TvPlayback
import tv.telvy.data.remote.createLoungeHttpClient
import tv.telvy.data.remote.sender.DefaultRemoteSender
import tv.telvy.data.remote.sender.SenderDiscovery
import tv.telvy.data.remote.testing.FakeLoungeServer
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * remote-sender AC-S44 (with the service not running): the phone's keep-alive is the app's started state (the
 * ProcessLifecycleOwner observer of `remoteSenderModule`, 10 s stop debounce). Leaving the app for more than 10 s
 * cancels the sender's bind poll; returning reconnects the remembered TV without pairing again.
 */
@RunWith(RobolectricTestRunner::class)
class SenderLifecycleTest {
    private val previousSink = Log.sink

    @BeforeTest
    fun quiet() {
        Log.sink = LogSink { _, _, _, _ -> }
    }

    @AfterTest
    fun restore() {
        Log.sink = previousSink
    }

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private fun TestScope.settle(duration: Duration = Duration.ZERO) {
        if (duration > Duration.ZERO) advanceTimeBy(duration)
        repeat(SETTLE_ROUNDS) { runCurrent() }
    }

    @Test
    fun senderAcS44LeavingTheAppCancelsThePollAndReturningReconnects() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = object : Clock {
            override fun now(): Instant = Instant.fromEpochMilliseconds(EPOCH_MS + testScheduler.currentTime)
        }
        val server = FakeLoungeServer(clock, dispatcher)
        val owner = Owner().apply { registry.currentState = Lifecycle.State.STARTED }
        val appScope = CoroutineScope(dispatcher)
        val visibility = DebouncedAppVisibility(owner.lifecycle.startedChanges(), appScope, initial = true)
        val sender = DefaultRemoteSender(
            secureStorage = InMemorySecureStorage(),
            keepAlive = ServiceAwareKeepAlive(visibility, SenderServiceState(), appScope),
            httpClient = createLoungeHttpClient(
                NetworkConfig(userAgent = "Telvy/test", maxRetries = 0),
                server.remoteEngine
            ),
            discovery = SenderDiscovery.None,
            dispatchers = TestDispatcherProvider(dispatcher),
            clock = clock,
            random = Random(SEED),
        )
        try {
            server.registerScreenForPairingCode(SCREEN_ID, CODE)
            settle()
            sender.connectWithCode(CODE)
            settle()
            assertIs<SenderState.Connected>(sender.state.value)
            assertEquals(1, server.openRemotePolls)
            owner.registry.currentState = Lifecycle.State.CREATED
            settle(9.seconds)
            assertEquals(1, server.openRemotePolls, "within the 10 s debounce")
            settle(3.seconds)
            assertEquals(0, server.openRemotePolls, "poll cancelled after > 10 s in the background")
            owner.registry.currentState = Lifecycle.State.STARTED
            settle(2.seconds)
            assertIs<SenderState.Connected>(sender.state.value)
            assertEquals(1, server.openRemotePolls)
            assertEquals(1, server.remoteRequests.count { it.path == "pairing/get_screen" }, "no new pairing")
        } finally {
            sender.close()
            appScope.cancel()
            settle()
        }
    }

    private class Env(scope: TestScope, val logs: RecordingLogSink) {
        val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val clock = object : Clock {
            override fun now(): Instant = Instant.fromEpochMilliseconds(EPOCH_MS + scope.testScheduler.currentTime)
        }
        val server = FakeLoungeServer(clock, dispatcher).apply { tokenOverride = TOKEN }
        val owner = Owner().apply { registry.currentState = Lifecycle.State.STARTED }
        val appScope = CoroutineScope(dispatcher)
        val service = SenderServiceState()
        val visibility = DebouncedAppVisibility(owner.lifecycle.startedChanges(), appScope, initial = true)
        val sender = DefaultRemoteSender(
            secureStorage = InMemorySecureStorage(),
            keepAlive = ServiceAwareKeepAlive(visibility, service, appScope),
            httpClient = createLoungeHttpClient(
                NetworkConfig(userAgent = "Telvy/test", maxRetries = 0),
                server.remoteEngine,
            ),
            discovery = SenderDiscovery.None,
            dispatchers = TestDispatcherProvider(dispatcher),
            clock = clock,
            random = Random(SEED),
        )

        fun close() {
            sender.close()
            appScope.cancel()
        }
    }

    private fun TestScope.connectActive(env: Env) {
        env.server.registerScreenForPairingCode(SCREEN_ID, CODE, TV_NAME)
        settle()
        backgroundScope.launch { env.sender.connectWithCode(CODE) }
        settle()
        tvState(env)
        val state = env.sender.state.value
        assertIs<SenderState.Connected>(state)
        assertEquals(ApprovalState.Active, state.approval)
    }

    private fun TestScope.tvState(env: Env, state: String = "1") {
        env.server.screenSend(
            "nowPlaying",
            mapOf("videoId" to VIDEO_ID, "currentTime" to "10.000", "duration" to "100.000", "state" to state),
        )
        settle()
    }

    /**
     * remote-sender AC-S55 and AC-S65: with the service running and no started activity the bind poll stays open
     * beyond the 10 s debounce, notification commands reach the Lounge (also after a reconnect), and stopping the
     * service then ends the poll; no log record names the screen, token, code, device, TV or video.
     */
    @Test
    fun senderAcS55ServiceKeepsThePollAndCommandsReachTheTv() = runTest {
        val logs = RecordingLogSink()
        Log.sink = logs
        Log.minLevel = LogLevel.Debug
        val env = Env(this, logs)
        try {
            connectActive(env)
            env.service.set(true)
            env.owner.registry.currentState = Lifecycle.State.CREATED
            settle(30.seconds)
            assertEquals(1, env.server.openRemotePolls, "the service keeps the bind session")
            backgroundScope.launch { env.sender.perform(SenderAction.Toggle) }
            settle()
            assertEquals(1, env.server.remoteOutgoing.count { it.name == "pause" })
            // The poll is cut (Doze): a notification command reconnects at once and is sent after it.
            env.server.endRemotePolls()
            env.server.failNextRemote(500)
            settle()
            backgroundScope.launch { env.sender.perform(SenderAction.SeekForward) }
            settle()
            tvState(env, state = "2")
            assertEquals(1, env.server.remoteOutgoing.count { it.name == "seekTo" })
            env.service.set(false)
            settle()
            assertEquals(0, env.server.openRemotePolls, "no activity, no service: the poll ends")
            val deviceId = env.server.remoteRequests.firstNotNullOf { it.query["id"] }
            val records = logs.entries.joinToString("\n") { "${it.tag} ${it.message} ${it.throwable}" }
            assertTrue(records.isNotEmpty())
            listOf(SCREEN_ID, TOKEN, CODE, deviceId, TV_NAME, VIDEO_ID).forEach {
                assertTrue(it !in records, "log leaks $it")
            }
            assertTrue(Regex("""\b\d{1,3}(\.\d{1,3}){3}\b""").find(records) == null, "no IPv4 address")
        } finally {
            env.close()
            settle()
            Log.minLevel = LogLevel.Warn
        }
    }

    /** remote-sender AC-S54: a started activity keeps the connection after the service stops. */
    @Test
    fun senderAcS54StartedActivityKeepsTheConnectionAfterTheServiceStops() = runTest {
        val env = Env(this, RecordingLogSink())
        try {
            connectActive(env)
            env.service.set(true)
            settle()
            env.service.set(false)
            settle(30.seconds)
            assertIs<SenderState.Connected>(env.sender.state.value)
            assertEquals(1, env.server.openRemotePolls)
        } finally {
            env.close()
            settle()
        }
    }

    /** remote-sender AC-S54: the inactivity and unreachable timers (background only) and the not-connected stop. */
    @Test
    fun senderAcS54StopConditions() = runTest {
        val tv = ScreenInfo(null, TV_NAME, ScreenKind.Telvy)
        fun connected(state: TvPlayState?, online: Boolean = true, approval: ApprovalState = ApprovalState.Active) =
            SenderState.Connected(
                tv,
                approval,
                online,
                state?.let {
                    TvPlayback(
                        videoId = null,
                        state = it,
                        position = Duration.ZERO,
                        positionAt = Instant.fromEpochMilliseconds(0),
                        duration = null,
                        volume = null,
                        muted = null,
                        hasPrevious = false,
                        hasNext = false,
                    )
                },
                null,
            )
        suspend fun stopAfter(state: SenderState, started: Boolean = false): Pair<SenderStopReason?, Duration> {
            val start = testScheduler.currentTime
            val reason = withTimeoutOrNull(1.hours) {
                awaitSenderServiceStop(MutableStateFlow(state), MutableStateFlow(started))
            }
            return reason to (testScheduler.currentTime - start).milliseconds
        }
        listOf(SenderState.Idle, SenderState.Lost(tv, LostReason.LinkRevoked), SenderState.Connecting(tv)).forEach {
            assertEquals(SenderStopReason.NotConnected to Duration.ZERO, stopAfter(it, started = true), "$it")
        }
        listOf(TvPlayState.Idle, TvPlayState.Ended, TvPlayState.Unstarted, TvPlayState.Paused, null).forEach {
            assertEquals(SenderStopReason.Inactive to 10.minutes, stopAfter(connected(it)), "$it")
        }
        assertEquals(
            SenderStopReason.Inactive to 10.minutes,
            stopAfter(connected(TvPlayState.Playing, approval = ApprovalState.WaitingForTv)),
        )
        assertEquals(
            SenderStopReason.Unreachable to 5.minutes,
            stopAfter(connected(TvPlayState.Playing, online = false)),
        )
        assertEquals(SenderStopReason.Unreachable to 5.minutes, stopAfter(SenderState.Reconnecting(tv, 3)))
        assertEquals(null to 1.hours, stopAfter(connected(TvPlayState.Playing)), "playing never stops")
        assertEquals(null to 1.hours, stopAfter(connected(TvPlayState.Paused), started = true), "foreground")

        // Leaving the app restarts the timer; a change between inactive states does not.
        val state = MutableStateFlow<SenderState>(connected(TvPlayState.Paused))
        val started = MutableStateFlow(true)
        val start = testScheduler.currentTime
        var stoppedAt = -1L
        backgroundScope.launch {
            awaitSenderServiceStop(state, started)
            stoppedAt = testScheduler.currentTime - start
        }
        advanceTimeBy(20.minutes)
        started.value = false
        advanceTimeBy(6.minutes)
        state.value = connected(TvPlayState.Ended)
        advanceTimeBy(5.minutes)
        runCurrent()
        assertEquals((20 + 10).minutes.inWholeMilliseconds, stoppedAt)

        // A connection flapping between Reconnecting and waiting for the TV still ends after 10 min (emulator run).
        val flapping = MutableStateFlow<SenderState>(SenderState.Reconnecting(tv, 1))
        val flapStart = testScheduler.currentTime
        var flapStop: Pair<SenderStopReason, Long>? = null
        backgroundScope.launch {
            val reason = awaitSenderServiceStop(flapping, MutableStateFlow(false))
            flapStop = reason to testScheduler.currentTime - flapStart
        }
        repeat(30) {
            advanceTimeBy(30.seconds)
            flapping.value = if (it % 2 == 0) {
                connected(TvPlayState.Paused, approval = ApprovalState.WaitingForTv)
            } else {
                SenderState.Reconnecting(tv, 1)
            }
        }
        runCurrent()
        assertEquals(SenderStopReason.Inactive to 10.minutes.inWholeMilliseconds, flapStop)
    }

    private companion object {
        const val CODE = "123456789012"
        const val SCREEN_ID = "synthscreenSENDER0001xyz"
        const val SEED = 11
        const val SETTLE_ROUNDS = 8
        const val EPOCH_MS = 1_780_000_000_000L
        const val TOKEN = "synthTOKENsenderLifecycle"
        const val TV_NAME = "Synthetic Living Room"
        const val VIDEO_ID = "dQw4w9WgXcQ"
    }
}
