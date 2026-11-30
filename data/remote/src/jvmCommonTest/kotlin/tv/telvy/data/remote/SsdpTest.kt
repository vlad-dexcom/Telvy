@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, LoopbackForTestsOnly::class)

package tv.telvy.data.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import tv.telvy.data.remote.api.DiscoveryStatus
import tv.telvy.data.remote.api.LinkCodeState
import tv.telvy.data.remote.api.LoungeStatus
import tv.telvy.data.remote.testing.LanTestHarness
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Clock

class SsdpTest {
    private val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address

    @Test
    fun ac37AnswersDialSearchesWithTheRequiredHeaders() = withHarness { harness ->
        val http = assertNotNull(harness.httpAddress)
        val replies = ssdpExchange(mSearch().toByteArray())
        val reply = replies.single()
        val headers = reply.split("\r\n").drop(1).filter { ':' in it }
            .associate { it.substringBefore(':').uppercase() to it.substringAfter(':').trim() }
        assertTrue(reply.startsWith("HTTP/1.1 200 OK\r\n"))
        assertEquals("max-age=1800", headers["CACHE-CONTROL"])
        assertEquals("", headers["EXT"])
        assertEquals("http://${hostOf(http)}/dd.xml", headers["LOCATION"])
        assertEquals(SsdpResponder.DIAL_ST, headers["ST"])
        assertEquals("uuid:${LanTestHarness.UDN}::${SsdpResponder.DIAL_ST}", headers["USN"])
        assertTrue(headers["SERVER"].orEmpty().isNotEmpty())
        assertTrue(headers["BOOTID.UPNP.ORG"].orEmpty().all { it.isDigit() })
        assertEquals(1, ssdpExchange(mSearch("ssdp:all").toByteArray()).size)
    }

    @Test
    fun ac37IgnoresEverythingElseAndLimitsPerSource() = withHarness {
        listOf(
            mSearch("urn:schemas-upnp-org:device:MediaRenderer:1").toByteArray(),
            mSearch().replace("M-SEARCH * HTTP/1.1", "M-SEARCH  * HTTP/1.1").toByteArray(),
            mSearch().replace("\"ssdp:discover\"", "ssdp:discover").toByteArray(),
            (mSearch().removeSuffix("\r\n") + "X: ${"a".repeat(2100)}\r\n\r\n").toByteArray(),
            mSearch().toByteArray() + byteArrayOf(0xC3.toByte(), 0x28),
            "NOTIFY * HTTP/1.1\r\n\r\n".toByteArray(),
        ).forEach { payload -> assertEquals(emptyList(), ssdpExchange(payload, waitMs = 600)) }
        Thread.sleep(1_100)
        assertTrue(ssdpExchange(mSearch().toByteArray(), times = 5).size <= 2)
    }

    @Test
    fun ac68SocketsAreBoundToTheGroupAndLanAddressesOnly() = withHarness { harness ->
        val receive = harness.sockets.single { it.kind == LanSocketKind.SsdpReceive }.localAddress as InetSocketAddress
        assertEquals(InetSocketAddress(SSDP_GROUP, 1900), receive)
        val replies = harness.sockets.filter { it.kind == LanSocketKind.SsdpReply }
        assertEquals(1, replies.size)
        assertEquals(loopback, (replies.single().localAddress as InetSocketAddress).address)
        harness.sockets.forEach { assertTrue(!(it.localAddress as InetSocketAddress).address.isAnyLocalAddress, "$it") }
        // A unicast datagram to the host on port 1900 is not delivered to the group socket: no reply.
        assertEquals(emptyList(), ssdpExchange(mSearch().toByteArray(), target = loopback))
    }

    @Test
    fun ac68RepliesNeverGoOutsideTheSubnet() {
        // The reply socket's LAN address is 10.0.0.1/24; the search comes from 127.0.0.1, outside that subnet.
        val lan = LanInterfaces.forTests(
            listOf(InterfaceInfo("en0", true, false, false, false, true, listOf(InetAddress.getByName("10.0.0.1") to 24))),
        ).select().single()
        val sockets = LanSockets(null)
        val receiver = sockets.ssdpReceiver(listOf(NetworkInterface.getByInetAddress(loopback)))
        val reply = sockets.replySocket(loopback)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val responder = SsdpResponder(LanTestHarness.UDN, listOf(SsdpReplier(lan, reply, 1234)), Dispatchers.IO, Clock.System, Random)
        scope.launch { responder.serve(this, receiver) }
        try {
            assertEquals(emptyList(), ssdpExchange(mSearch().toByteArray()))
        } finally {
            receiver.close()
            reply.close()
            scope.cancel()
        }
    }

    @Test
    fun ac69WindowsHasNoDiscoveryButLoungeAndLinkCodeWork() = runTest {
        val harness = LanTestHarness(RealDispatchers, osName = "Windows 11")
        withRemote(RemoteEnv(this, discovery = harness.discovery)) {
            assertEquals(DiscoveryStatus.UnsupportedPlatform, running.discovery)
            assertTrue(harness.sockets.isEmpty())
            assertEquals(LoungeStatus.Connected, running.lounge)
            assertEquals(12, remote.linkCodes().filterIsInstance<LinkCodeState.Code>().first().digits.length)
        }
    }
}
