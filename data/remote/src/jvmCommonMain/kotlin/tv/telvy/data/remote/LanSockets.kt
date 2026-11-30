package tv.telvy.data.remote

import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.SocketAddress
import java.net.StandardSocketOptions

/** Every socket [LanSockets] creates, with its local address (the test harness records them, AC-68). */
public fun interface LanSocketObserver {
    public fun created(kind: LanSocketKind, localAddress: SocketAddress)
}

public enum class LanSocketKind { HttpListener, SsdpReceive, SsdpReply, TestSender }

/**
 * The only place that may create sockets (§3.6, detekt rule AC-41), and only with an explicit, non-wildcard local
 * address: the DIAL HTTP listener on a LAN address, the SSDP receive socket on the group address, and the SSDP reply
 * sockets on a LAN address.
 */
internal class LanSockets(private val observer: LanSocketObserver?) {
    fun httpListener(address: Inet4Address): ServerSocket {
        requireSpecific(address)
        return ServerSocket(0, BACKLOG, address).also { observer?.created(LanSocketKind.HttpListener, it.localSocketAddress) }
    }

    /** Bound to `239.255.255.250:1900`; joins the group only on [interfaces]; multicast loopback off. */
    fun ssdpReceiver(interfaces: List<NetworkInterface?>): MulticastSocket {
        val socket = MulticastSocket(InetSocketAddress(SSDP_GROUP, SSDP_PORT))
        try {
            socket.setOption(StandardSocketOptions.IP_MULTICAST_LOOP, false)
            val group = InetSocketAddress(SSDP_GROUP, 0)
            interfaces.filterNotNull().distinct().forEach { socket.joinGroup(group, it) }
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            socket.close()
            throw e
        }
        observer?.created(LanSocketKind.SsdpReceive, socket.localSocketAddress)
        return socket
    }

    fun replySocket(address: Inet4Address): DatagramSocket {
        requireSpecific(address)
        return DatagramSocket(InetSocketAddress(address, 0)).also {
            observer?.created(LanSocketKind.SsdpReply, it.localSocketAddress)
        }
    }

    /** Test harness only: a UDP socket on an explicit (loopback) address that sends M-SEARCH datagrams. */
    fun testSender(address: Inet4Address): DatagramSocket {
        requireSpecific(address)
        return DatagramSocket(InetSocketAddress(address, 0)).also {
            observer?.created(LanSocketKind.TestSender, it.localSocketAddress)
        }
    }

    private fun requireSpecific(address: InetAddress) {
        require(!address.isAnyLocalAddress && !address.isMulticastAddress) { "Wildcard or multicast bind" }
    }

    companion object {
        val SSDP_GROUP: InetAddress = InetAddress.getByAddress(byteArrayOf(239.toByte(), 255.toByte(), 255.toByte(), 250.toByte()))
        const val SSDP_PORT: Int = 1900
        private const val BACKLOG = 8
    }
}

/** Tests only (§3.10): a UDP socket on a loopback address for sending M-SEARCH datagrams to the harness. */
@LoopbackForTestsOnly
public fun openLoopbackTestSender(observer: LanSocketObserver? = null): DatagramSocket {
    val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)) as Inet4Address
    return LanSockets(observer).testSender(loopback)
}
