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
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.data.remote.DialLaunchResult
import tv.telvy.data.remote.LanInterfaces
import tv.telvy.data.remote.LoopbackForTestsOnly
import tv.telvy.data.remote.RealDispatchers
import tv.telvy.data.remote.RemoteDiscovery
import tv.telvy.data.remote.RemoteEnv
import tv.telvy.data.remote.api.DiscoveryStatus
import tv.telvy.data.remote.api.PairingVia
import tv.telvy.data.remote.api.RemoteControlState
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.DiscoveredScreen
import tv.telvy.data.remote.api.sender.DiscoveryState
import tv.telvy.data.remote.api.sender.ScreenKind
import tv.telvy.data.remote.api.sender.SenderError
import tv.telvy.data.remote.api.sender.SenderResult
import tv.telvy.data.remote.api.sender.SenderState
import tv.telvy.data.remote.testing.FakeDialScreen
import tv.telvy.data.remote.testing.LanTestHarness
import tv.telvy.data.remote.waitFor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Path D (remote-sender §3.3/§3.4): DIAL launch, then `get_screen` polling, on real loopback sockets. */
class DialPairingTest {
    private fun dial() = DialDiscovery(
        dispatchers = RealDispatchers,
        interfaces = LanInterfaces.loopbackForTests(),
        networkChanges = kotlinx.coroutines.flow.emptyFlow(),
        socketObserver = null,
        clock = kotlin.time.Clock.System,
        random = kotlin.random.Random,
        searchWindow = 30.seconds,
    )

    /** Finds a TV in real time (the search sockets run on real threads). */
    @Suppress("RedundantSuspendModifier")
    private suspend fun find(discovery: DialDiscovery): DiscoveredScreen = withContext(Dispatchers.Default) {
        withTimeout(15.seconds) {
            val found = discovery.discover().first { it is DiscoveryState.Found && it.screens.isNotEmpty() }
            (found as DiscoveryState.Found).screens.single()
        }
    }

    @Test
    fun senderAcS13GetScreenIsPolledEverySecondForAtMost15s() = runTest {
        val tv = FakeDialScreen()
        val discovery = dial()
        try {
            withSender(SenderEnv(this, discovery = discovery)) {
                val screen = find(discovery)
                assertEquals(SenderResult.Failed(SenderError.Network), sender.connect(screen))
                val polls = requests("pairing/get_screen")
                assertTrue(polls.size in 15..16, "polls: ${polls.size}")
                val launched = tv.requests.single { it.requestLine.startsWith("POST") }.body
                val code = launched.substringAfter("pairingCode=").substringBefore('&')
                polls.forEach { assertEquals(code, it.form["pairing_code"]) }
                assertEquals(SenderState.Idle, state)

                // The TV registers the code (what a real TV's DIAL server makes it do): the first poll succeeds.
                tv.launch = { request ->
                    val next = request.body.substringAfter("pairingCode=").substringBefore('&')
                    server.registerScreenForPairingCode(SenderEnv.SCREEN_ID, next, "Fake TV")
                    FakeDialScreen.response(201, "")
                }
                advance(6.seconds)
                Thread.sleep(5_100) // the DIAL launch limit is per TV in real time (1 per 5 s)
                assertEquals(SenderResult.Ok, sender.connect(screen))
                assertEquals(polls.size + 1, requests("pairing/get_screen").size)
                val second = requests("pairing/get_screen").last().form["pairing_code"]
                assertNotEquals(code, second, "a fresh UUID per attempt")
                assertEquals(ApprovalState.WaitingForTv, connected.approval)
                assertEquals(ScreenKind.Telvy, connected.screen.kind)
            }
        } finally {
            tv.close()
        }
    }

    @Test
    fun senderAcS14DiscoveredTelvyReceiverPromptsForThePhone() = runTest {
        val harness = LanTestHarness(RealDispatchers)
        // The receiver's DIAL runs in real time (its sockets are real); in virtual time its 30 s interface re-check
        // would fire at once.
        val realTime = object : RemoteDiscovery {
            override suspend fun run(
                screenName: String,
                udn: String,
                onLaunch: suspend (pairingCode: String) -> DialLaunchResult,
                onStatus: (DiscoveryStatus) -> Unit,
            ) = withContext(Dispatchers.IO) { harness.discovery.run(screenName, udn, onLaunch, onStatus) }
        }
        val receiver = RemoteEnv(this, discovery = realTime)
        val discovery = dial()
        val phone = SenderEnv(this, receiver = receiver, discovery = discovery)
        receiver.start()
        phone.start()
        try {
            waitFor {
                receiver.settle().let {
                    (receiver.state as? RemoteControlState.Running)?.discovery == DiscoveryStatus.Advertising
                }
            }
            val screen = find(discovery)
            assertEquals("Telvy (macOS)", screen.name)
            assertEquals(ScreenKind.Telvy, screen.kind)
            // While the DIAL launch crosses real sockets into the receiver, virtual time must not jump ahead (the
            // receiver's Lounge request timeout would fire at once): a yielding task keeps the scheduler busy.
            val spinner = backgroundScope.launch(phone.dispatcher) { while (isActive) yield() }
            val result = phone.sender.connect(screen)
            spinner.cancel()
            assertEquals(SenderResult.Ok, result)
            receiver.settle()
            phone.settle()
            assertEquals(1, receiver.count("pairing/register_pairing_code"))
            val request = receiver.requests.single()
            assertEquals("Telvy (Android)", request.device.name)
            assertEquals(PairingVia.Discovery, request.via)
            assertIs<SenderState.Connected>(phone.state)
            assertEquals(ApprovalState.WaitingForTv, phone.connected.approval)
        } finally {
            phone.stop()
            receiver.stop()
            Log.minLevel = LogLevel.Warn
        }
    }
}
