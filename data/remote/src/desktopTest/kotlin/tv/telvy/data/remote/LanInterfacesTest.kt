package tv.telvy.data.remote

import tv.telvy.data.remote.api.DiscoveryStatus
import tv.telvy.data.remote.testing.LanTestHarness
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LanInterfacesTest {
    @Suppress("LongParameterList")
    private fun nif(
        name: String,
        vararg addresses: Pair<String, Int>,
        up: Boolean = true,
        loopback: Boolean = false,
        virtual: Boolean = false,
        p2p: Boolean = false,
        multicast: Boolean = true,
    ) = InterfaceInfo(
        name = name,
        isUp = up,
        isLoopback = loopback,
        isVirtual = virtual,
        isPointToPoint = p2p,
        supportsMulticast = multicast,
        addresses = addresses.map { (a, p) -> InetAddress.getByName(a) to p },
    )

    private fun selected(vararg interfaces: InterfaceInfo) =
        LanInterfaces.forTests(interfaces.toList()).select().map { "${it.address.hostAddress}/${it.prefix}" }

    @Test
    fun ac34SelectsOnlyPrivateIpv4OnUsableInterfaces() {
        assertEquals(
            listOf("10.1.2.3/8", "172.16.0.5/12", "172.31.255.1/16", "192.168.1.20/24"),
            selected(
                nif("en0", "10.1.2.3" to 8, "fe80::1" to 64, "2001:db8::1" to 64),
                nif("en1", "172.16.0.5" to 12, "172.31.255.1" to 16, "172.32.0.1" to 16, "172.15.0.1" to 16),
                nif("wlan0", "192.168.1.20" to 24, "169.254.3.3" to 16, "100.64.0.9" to 10, "8.8.8.8" to 24),
            ),
        )
        // Interface flags and VPN names.
        listOf(
            nif("en2", "192.168.1.2" to 24, up = false),
            nif("lo0", "192.168.1.2" to 24, loopback = true),
            nif("vnic0", "192.168.1.2" to 24, virtual = true),
            nif("en3", "192.168.1.2" to 24, p2p = true),
            nif("en4", "192.168.1.2" to 24, multicast = false),
            nif("tun0", "10.8.0.2" to 24),
            nif("utun3", "10.8.0.2" to 24),
            nif("wg0", "10.8.0.2" to 24),
            nif("ppp0", "10.8.0.2" to 24),
            nif("lo", "127.0.0.1" to 8),
        ).forEach { assertEquals(emptyList(), selected(it), it.name) }
        // Prefix 8..30 only.
        assertEquals(emptyList(), selected(nif("en5", "10.0.0.1" to 31, "192.168.0.1" to 32, "10.0.0.2" to 7)))
        // At most 4 addresses.
        val addresses = List(6) { InetAddress.getByName("192.168.$it.1") to 24 }
        val many = InterfaceInfo("en6", true, false, false, false, true, addresses)
        assertEquals(4, LanInterfaces.forTests(listOf(many)).select().size)
    }

    @Test
    fun ac34SubnetMembership() {
        val lan = LanInterfaces.forTests(listOf(nif("en0", "192.168.1.20" to 24))).select().single()
        assertTrue(lan.contains(InetAddress.getByName("192.168.1.200")))
        assertTrue(!lan.contains(InetAddress.getByName("192.168.2.1")))
        assertTrue(!lan.contains(InetAddress.getByName("fe80::1")))
    }

    @Test
    fun ac35NoEligibleInterfaceMeansNoSockets() {
        val harness = LanTestHarness(RealDispatchers, interfaces = LanInterfaces.forTests(emptyList()))
        withHarness(harness) {
            assertEquals(DiscoveryStatus.NoLanInterface, it.status)
            assertTrue(it.sockets.isEmpty())
        }
    }
}
