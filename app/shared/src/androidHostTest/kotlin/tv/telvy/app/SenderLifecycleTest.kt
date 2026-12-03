@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.app

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogSink
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.core.testing.TestDispatcherProvider
import tv.telvy.data.remote.api.sender.SenderState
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
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * remote-sender AC-S44 (before PR-S3): the phone's keep-alive is the app's started state (the ProcessLifecycleOwner
 * observer of `remoteSenderModule`, 10 s stop debounce). Leaving the app for more than 10 s cancels the sender's bind
 * poll; returning reconnects the remembered TV without pairing again.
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
            keepAlive = VisibilityKeepAlive(visibility),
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

    private companion object {
        const val CODE = "123456789012"
        const val SCREEN_ID = "synthscreenSENDER0001xyz"
        const val SEED = 11
        const val SETTLE_ROUNDS = 8
        const val EPOCH_MS = 1_780_000_000_000L
    }
}
