package tv.telvy.data.remote

import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.StandardProtocolFamily
import java.net.StandardSocketOptions
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel

/** Every socket [LanSockets] creates, with its local address (the test harness records them, AC-68). */
public fun interface LanSocketObserver {
    public fun created(kind: LanSocketKind, localAddress: SocketAddress)
}

public enum class LanSocketKind { HttpListener, SsdpReceive, SsdpReply, TestSender, SsdpSearch, DialClient }

/**
 * The only place that may create sockets (§3.6, detekt rule AC-41), and only with an explicit, non-wildcard local
 * address: the DIAL HTTP listener on a LAN address, the SSDP receive socket on the group address, the SSDP reply
 * sockets on a LAN address, and the sender's SSDP search and DIAL client sockets on a LAN address (remote-sender §3.4).
 */
internal class LanSockets(private val observer: LanSocketObserver?) {
    fun httpListener(address: Inet4Address): LanListener {
        requireSpecific(address)
        val socket = ServerSocket(0, BACKLOG, address)
        observer?.created(LanSocketKind.HttpListener, socket.localSocketAddress)
        return LanListener(socket)
    }

    /** Bound to `239.255.255.250:1900`; joins the group only on [interfaces]; multicast loopback off. */
    fun ssdpReceiver(interfaces: List<NetworkInterface?>): LanDatagramSocket {
        val socket = MulticastSocket(InetSocketAddress(SSDP_GROUP, SSDP_PORT))
        try {
            // setOption(IP_MULTICAST_LOOP) needs Android API 33; the legacy setter works everywhere (true = disabled).
            @Suppress("DEPRECATION")
            socket.loopbackMode = true
            val group = InetSocketAddress(SSDP_GROUP, 0)
            interfaces.filterNotNull().distinct().forEach { socket.joinGroup(group, it) }
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            socket.close()
            throw e
        }
        observer?.created(LanSocketKind.SsdpReceive, socket.localSocketAddress)
        return LanDatagramSocket(socket)
    }

    fun replySocket(address: Inet4Address): LanDatagramSocket {
        requireSpecific(address)
        val socket = DatagramSocket(InetSocketAddress(address, 0))
        observer?.created(LanSocketKind.SsdpReply, socket.localSocketAddress)
        return LanDatagramSocket(socket)
    }

    /**
     * Sender: the SSDP search socket on [lan] (port 0, TTL 1, multicast out on [lan]'s interface, multicast loopback
     * off). Replies arrive as unicast on the same socket (remote-sender §3.4). Loopback test addresses keep loopback on
     * (the TV under test is on the same host).
     */
    fun ssdpSearch(lan: LanAddress): LanDatagramSocket {
        requireSpecific(lan.address)
        val channel = DatagramChannel.open(StandardProtocolFamily.INET)
        try {
            channel.bind(InetSocketAddress(lan.address, 0))
            channel.setOption(StandardSocketOptions.IP_MULTICAST_TTL, 1)
            channel.setOption(StandardSocketOptions.IP_MULTICAST_LOOP, lan.address.isLoopbackAddress)
            lan.nif?.let { channel.setOption(StandardSocketOptions.IP_MULTICAST_IF, it) }
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            channel.close()
            throw e
        }
        observer?.created(LanSocketKind.SsdpSearch, channel.localAddress)
        return LanDatagramSocket(channel.socket(), multicastTtl = 1, channel = channel)
    }

    /** Sender: one DIAL HTTP request, bound to [address] before it connects (remote-sender §3.4). */
    fun dialClient(address: Inet4Address): LanClientSocket {
        requireSpecific(address)
        val socket = Socket()
        try {
            socket.bind(InetSocketAddress(address, 0))
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            socket.close()
            throw e
        }
        observer?.created(LanSocketKind.DialClient, socket.localSocketAddress)
        return LanClientSocket(socket)
    }

    /**
     * Test harness only: an IPv4-only UDP socket on an explicit loopback address whose multicast goes out on
     * [multicastInterface] (a dual-stack socket cannot send IPv4 multicast via loopback on macOS).
     */
    fun testSender(address: Inet4Address, multicastInterface: NetworkInterface?): LanDatagramSocket {
        requireSpecific(address)
        val channel = DatagramChannel.open(StandardProtocolFamily.INET)
        try {
            channel.bind(InetSocketAddress(address, 0))
            multicastInterface?.let { channel.setOption(StandardSocketOptions.IP_MULTICAST_IF, it) }
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            channel.close()
            throw e
        }
        observer?.created(LanSocketKind.TestSender, channel.localAddress)
        return LanDatagramSocket(channel.socket())
    }

    private fun requireSpecific(address: InetAddress) {
        require(!address.isAnyLocalAddress && !address.isMulticastAddress) { "Wildcard or multicast bind" }
    }

    companion object {
        val SSDP_GROUP: InetAddress = InetAddress.getByName("239.255.255.250")
        const val SSDP_PORT: Int = 1900
        private const val BACKLOG = 8
    }
}

/** A bound TCP listener; the only handle other code gets (the socket type stays in this file, AC-41). */
internal class LanListener(private val socket: ServerSocket) : Closeable {
    val localPort: Int get() = socket.localPort
    val isClosed: Boolean get() = socket.isClosed

    fun accept(): Socket = socket.accept()

    override fun close() {
        socket.close()
    }
}

/** A bound, outbound-only TCP client socket (the socket type stays in this file, AC-41 / AC-S9). */
internal class LanClientSocket(private val socket: Socket) : Closeable {
    val localAddress: SocketAddress get() = socket.localSocketAddress

    fun connect(peer: InetSocketAddress, timeoutMillis: Int) {
        socket.connect(peer, timeoutMillis)
    }

    fun setTimeout(millis: Int) {
        socket.soTimeout = millis
    }

    val input: java.io.InputStream get() = socket.getInputStream()
    val output: java.io.OutputStream get() = socket.getOutputStream()

    override fun close() {
        socket.close()
    }
}

/** A bound UDP socket (SSDP receive, reply or test sender). */
public class LanDatagramSocket internal constructor(
    private val socket: DatagramSocket,
    /** The multicast TTL this socket was configured with (search sockets: 1), for tests. */
    internal val multicastTtl: Int? = null,
    /** The channel behind [socket] (search sockets), used directly for [send]. */
    private val channel: DatagramChannel? = null,
) : Closeable {
    public val isClosed: Boolean get() = socket.isClosed
    public val localAddress: SocketAddress get() = socket.localSocketAddress

    public fun receive(packet: DatagramPacket) {
        socket.receive(packet)
    }

    /**
     * A channel-backed socket sends through the channel: Android's channel socket adaptor switches the channel to
     * non-blocking for a timed [receive], and its `send` then fails with `IllegalBlockingModeException` (found in the
     * remote-sender PR-S2 emulator check); `DatagramChannel.send` works in either mode. In non-blocking mode it may
     * send nothing (no room in the socket buffer). That is accepted: the sender sends every M-SEARCH 3 times
     * (`DialDiscovery.SEARCHES`) and each one gets its own reply.
     */
    public fun send(packet: DatagramPacket) {
        val target = channel
        if (target == null) {
            socket.send(packet)
        } else {
            target.send(ByteBuffer.wrap(packet.data, packet.offset, packet.length), packet.socketAddress)
        }
    }

    public fun setTimeout(millis: Int) {
        socket.soTimeout = millis
    }

    override fun close() {
        socket.close()
    }
}

/** Tests only (§3.10): a UDP socket on 127.0.0.1 that sends M-SEARCH datagrams (multicast via loopback). */
@LoopbackForTestsOnly
public fun openLoopbackTestSender(observer: LanSocketObserver? = null): LanDatagramSocket {
    val loopback = InetAddress.getByAddress(byteArrayOf(LoopbackFirst, 0, 0, 1)) as Inet4Address
    return LanSockets(observer).testSender(loopback, NetworkInterface.getByInetAddress(loopback))
}

private const val LoopbackFirst: Byte = 127
private const val LoopbackBacklog = 8

/** Tests only (remote-sender §3.10): a TCP listener on 127.0.0.1 for a fake DIAL TV. */
@LoopbackForTestsOnly
public fun openLoopbackTestListener(): LanTestListener =
    LanTestListener(ServerSocket(0, LoopbackBacklog, InetAddress.getByAddress(byteArrayOf(LoopbackFirst, 0, 0, 1))))

/** Tests only (remote-sender §3.10): the SSDP group socket on the loopback interface for a fake DIAL TV. */
@LoopbackForTestsOnly
public fun openLoopbackSsdpReceiver(observer: LanSocketObserver? = null): LanDatagramSocket {
    val loopback = InetAddress.getByAddress(byteArrayOf(LoopbackFirst, 0, 0, 1))
    return LanSockets(observer).ssdpReceiver(listOf(NetworkInterface.getByInetAddress(loopback)))
}

/** A loopback test listener; [accept] hands out [LanTestConnection]s. */
public class LanTestListener internal constructor(private val socket: ServerSocket) : Closeable {
    public val localPort: Int get() = socket.localPort

    public fun accept(): LanTestConnection = LanTestConnection(socket.accept())

    override fun close() {
        socket.close()
    }
}

/** One accepted test connection. */
public class LanTestConnection internal constructor(private val socket: Socket) : Closeable {
    public val input: java.io.InputStream get() = socket.getInputStream()
    public val output: java.io.OutputStream get() = socket.getOutputStream()

    public fun setTimeout(millis: Int) {
        socket.soTimeout = millis
    }

    override fun close() {
        socket.close()
    }
}
