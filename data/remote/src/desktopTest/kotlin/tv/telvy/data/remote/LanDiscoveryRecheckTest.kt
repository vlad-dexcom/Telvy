@file:Suppress("InjectDispatcher")

package tv.telvy.data.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import tv.telvy.data.remote.api.DiscoveryStatus
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds

/** Periodic interface re-checks (§3.5) on real loopback sockets, with the 30 s poll shortened to 100 ms. */
class LanDiscoveryRecheckTest {
    @Volatile
    private var lanUp = true
    private val created = CopyOnWriteArrayList<Pair<LanSocketKind, InetSocketAddress>>()
    private val statuses = CopyOnWriteArrayList<DiscoveryStatus>()

    private val discovery = LanDiscovery(
        dispatchers = RealDispatchers,
        interfaces = LanInterfaces({ if (lanUp) systemInterfaces() else emptyList() }, loopbackOnly = true),
        osName = "Mac OS X",
        networkChanges = kotlinx.coroutines.flow.emptyFlow(),
        multicastLock = MulticastLock.None,
        socketObserver = LanSocketObserver { kind, address -> created += kind to address as InetSocketAddress },
        clock = Clock.System,
        random = Random.Default,
        pollInterval = 100.milliseconds,
    )

    private fun listeners() = created.filter { it.first == LanSocketKind.HttpListener }.map { it.second }

    private fun <T> running(block: () -> T): T {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            discovery.run("Telvy (macOS)", UDN, { DialLaunchResult.Created }) { statuses += it }
        }
        try {
            waitFor { statuses.lastOrNull() == DiscoveryStatus.Advertising }
            return block()
        } finally {
            scope.cancel()
        }
    }

    private fun assertAnswers(http: InetSocketAddress) {
        assertEquals(200, get(http, "/dd.xml").status)
        assertEquals(1, ssdpExchange(mSearch().toByteArray()).size)
    }

    @Test
    fun unchangedInterfacesKeepAdvertisingAcrossReChecks() = running {
        val http = listeners().single()
        Thread.sleep(1_000) // About ten re-checks.
        assertAnswers(http)
        assertEquals(1, listeners().size, "an unchanged re-check must not rebind")
        assertEquals(1, created.count { it.first == LanSocketKind.SsdpReceive })
        assertEquals(listOf(DiscoveryStatus.Advertising), statuses)
    }

    @Test
    fun interfaceChangeRebindsTheListener() = running {
        val first = listeners().single()
        lanUp = false
        waitFor { statuses.lastOrNull() == DiscoveryStatus.NoLanInterface }
        assertFailsWith<IOException> { get(first, "/dd.xml") }
        lanUp = true
        waitFor { statuses.lastOrNull() == DiscoveryStatus.Advertising }
        assertEquals(2, listeners().size)
        Thread.sleep(500)
        assertAnswers(listeners().last())
    }

    private companion object {
        const val UDN = "0f1e2d3c-4b5a-4968-8776-5a4b3c2d1e0f"
    }
}
