package tv.telvy.data.remote

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.net.DatagramPacket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds

/** A reply socket on one LAN address, with the DIAL listener port of that address. */
internal class SsdpReplier(val lan: LanAddress, val socket: LanDatagramSocket, val httpPort: Int)

/**
 * SSDP `M-SEARCH` responder (§3.6): only datagrams ≤ 2 KiB, strict UTF-8, exact start line, `MAN: "ssdp:discover"`
 * and the DIAL ST (or `ssdp:all`); replies by unicast from the LAN address to same-subnet sources only; ≤ 10
 * replies/s total and ≤ 2/s per source; `MX` honoured up to 5 s. No `NOTIFY` (§7 decision 8).
 */
internal class SsdpResponder(
    private val udn: String,
    private val repliers: List<SsdpReplier>,
    private val dispatcher: CoroutineDispatcher,
    clock: Clock,
    private val random: Random,
) {
    private val perSource = WindowLimiter<String>(RemoteLimits.SSDP_PER_SOURCE, clock)
    private val total = WindowLimiter<Unit>(RemoteLimits.SSDP_TOTAL, clock)
    private val bootId = clock.now().epochSeconds

    @Suppress("CyclomaticComplexMethod", "LoopWithTooManyJumpStatements")
    suspend fun serve(scope: CoroutineScope, receiver: LanDatagramSocket) {
        val buffer = ByteArray(MAX_DATAGRAM + 1)
        while (scope.isActive && !receiver.isClosed) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                runInterruptible(dispatcher) { receiver.receive(packet) }
            } catch (_: IOException) {
                break
            }
            val source = packet.address ?: continue
            val replier = repliers.firstOrNull { it.lan.contains(source) } ?: continue
            if (packet.length > MAX_DATAGRAM) continue
            val search = parse(packet.data, packet.length) ?: continue
            val allowed = synchronized(this) {
                perSource.tryAcquire(source.hostAddress.orEmpty()) && total.tryAcquire(Unit)
            }
            if (!allowed) continue
            scope.launch(dispatcher) {
                delay(random.nextLong(0, search.mxSeconds * MS_PER_SECOND + 1).milliseconds)
                send(replier, source, packet.port, search.st)
            }
        }
    }

    private fun send(replier: SsdpReplier, target: InetAddress, port: Int, st: String) {
        if (!replier.lan.contains(target)) return
        val host = replier.lan.address.hostAddress
        val text = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("CACHE-CONTROL: max-age=1800\r\n")
            append("EXT:\r\n")
            append("LOCATION: http://$host:${replier.httpPort}/dd.xml\r\n")
            append("SERVER: Telvy UPnP/1.1 DIAL/2.1\r\n")
            append("ST: $st\r\n")
            append("USN: uuid:$udn::$DIAL_ST\r\n")
            append("BOOTID.UPNP.ORG: $bootId\r\n\r\n")
        }
        val bytes = text.encodeToByteArray()
        try {
            replier.socket.send(DatagramPacket(bytes, bytes.size, target, port))
        } catch (_: IOException) {
            // The reply socket was closed (discovery stopping) or the peer is unreachable.
        }
    }

    class Search(val st: String, val mxSeconds: Long)

    companion object {
        const val MAX_DATAGRAM: Int = 2048
        const val DIAL_ST: String = "urn:dial-multiscreen-org:service:dial:1"
        private const val MAX_MX = 5L
        private const val MS_PER_SECOND = 1000L

        /** A valid DIAL search, or null for anything else. */
        @Suppress("ReturnCount")
        fun parse(data: ByteArray, length: Int): Search? {
            val text = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data, 0, length)).toString()
            } catch (_: CharacterCodingException) {
                return null
            }
            val lines = text.split("\r\n")
            if (lines.firstOrNull() != "M-SEARCH * HTTP/1.1") return null
            val headers = lines.drop(1).takeWhile { it.isNotEmpty() }.mapNotNull { line ->
                val colon = line.indexOf(':')
                if (colon <= 0) return@mapNotNull null
                line.substring(0, colon).trim().uppercase() to line.substring(colon + 1).trim()
            }.toMap()
            if (headers["MAN"] != "\"ssdp:discover\"") return null
            val st = headers["ST"]?.takeIf { it == DIAL_ST || it == "ssdp:all" } ?: return null
            val mx = headers["MX"]?.toLongOrNull()?.coerceIn(0, MAX_MX) ?: 1L
            return Search(if (st == "ssdp:all") DIAL_ST else st, mx)
        }
    }
}
