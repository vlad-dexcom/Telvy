@file:Suppress("InjectDispatcher")
@file:OptIn(LoopbackForTestsOnly::class)

package tv.telvy.data.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.data.remote.testing.LanTestHarness
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

object RealDispatchers : DispatcherProvider {
    override val main = Dispatchers.Default
    override val io = Dispatchers.IO
    override val default = Dispatchers.Default
}

// Real-socket tests run only in desktopTest: a second test JVM (androidHostTest) joining 239.255.255.250:1900 at the
// same time would answer the other JVM's searches.

/** Starts [harness] on real sockets and stops it (closing every socket) after [block]. */
fun <T> withHarness(harness: LanTestHarness = LanTestHarness(RealDispatchers), block: (LanTestHarness) -> T): T {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    harness.start(scope)
    try {
        waitFor { harness.status != null }
        return block(harness)
    } finally {
        scope.cancel()
    }
}

fun waitFor(timeoutMs: Long = 5_000, condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!condition()) {
        check(System.currentTimeMillis() < deadline) { "condition not met in $timeoutMs ms" }
        Thread.sleep(10)
    }
}

class HttpReply(val raw: String) {
    val status: Int? = raw.lineSequence().firstOrNull()?.split(' ')?.getOrNull(1)?.toIntOrNull()
    val headers: Map<String, String> = raw.substringBefore("\r\n\r\n").lines().drop(1)
        .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
    val body: String = raw.substringAfter("\r\n\r\n", "")
}

/** Sends [request] verbatim and reads until the server closes; empty when it closed without a response. */
fun rawHttp(address: InetSocketAddress, request: String, readTimeoutMs: Int = 7_000): HttpReply =
    Socket(address.address, address.port).use { socket ->
        socket.soTimeout = readTimeoutMs
        socket.getOutputStream().write(request.toByteArray())
        socket.getOutputStream().flush()
        HttpReply(readAll(socket))
    }

fun readAll(socket: Socket): String {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    try {
        while (true) {
            val n = socket.getInputStream().read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
        }
    } catch (_: java.io.IOException) {
        // Reset or timeout: whatever was read is the answer.
    }
    return out.toString(Charsets.UTF_8.name())
}

fun get(address: InetSocketAddress, path: String, extra: String = "", host: String = hostOf(address)) =
    rawHttp(address, "GET $path HTTP/1.1\r\nHost: $host\r\n$extra\r\n")

fun post(address: InetSocketAddress, body: String, extra: String = "", host: String = hostOf(address)) = rawHttp(
    address,
    "POST /apps/YouTube HTTP/1.1\r\nHost: $host\r\nContent-Type: application/x-www-form-urlencoded\r\n" +
        "Content-Length: ${body.toByteArray().size}\r\n$extra\r\n$body",
)

/** A synthetic 10.0.0.1/24 LAN address: a loopback peer is outside its subnet. */
internal fun tenNetwork(): List<LanAddress> {
    val address = InetAddress.getByName("10.0.0.1") to 24
    val info = InterfaceInfo("en0", true, false, false, false, true, listOf(address))
    return LanInterfaces.forTests(listOf(info)).select()
}

fun hostOf(address: InetSocketAddress) = "${address.address.hostAddress}:${address.port}"

val SSDP_GROUP: InetAddress = InetAddress.getByName("239.255.255.250")

fun mSearch(st: String = SsdpResponder.DIAL_ST, mx: Int = 0) =
    "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: $mx\r\nST: $st\r\n\r\n"

/** Sends [payload] and collects replies for [waitMs]. */
@Suppress("LoopWithTooManyJumpStatements")
fun ssdpExchange(
    payload: ByteArray,
    target: InetAddress = SSDP_GROUP,
    times: Int = 1,
    waitMs: Int = 1_500,
): List<String> {
    val sender = openLoopbackTestSender()
    try {
        repeat(times) { sender.send(DatagramPacket(payload, payload.size, target, LanSockets.SSDP_PORT)) }
        val replies = mutableListOf<String>()
        val deadline = System.currentTimeMillis() + waitMs
        while (true) {
            val left = (deadline - System.currentTimeMillis()).toInt()
            if (left <= 0) break
            sender.setTimeout(left)
            val packet = DatagramPacket(ByteArray(4096), 4096)
            try {
                sender.receive(packet)
            } catch (_: SocketTimeoutException) {
                break
            }
            replies += String(packet.data, 0, packet.length, Charsets.UTF_8)
        }
        return replies
    } finally {
        sender.close()
    }
}
