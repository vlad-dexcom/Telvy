package tv.telvy.data.remote.testing

import tv.telvy.data.remote.LanDatagramSocket
import tv.telvy.data.remote.LanTestConnection
import tv.telvy.data.remote.LanTestListener
import tv.telvy.data.remote.LoopbackForTestsOnly
import tv.telvy.data.remote.openLoopbackSsdpReceiver
import tv.telvy.data.remote.openLoopbackTestListener
import tv.telvy.data.remote.openLoopbackTestSender
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** One HTTP request the [FakeDialScreen] received (head lines and body, verbatim). */
public class RecordedDialRequest(
    public val requestLine: String,
    public val headers: List<String>,
    public val body: String
) {
    public fun header(name: String): String? =
        headers.firstOrNull {
            it.substringBefore(
                ':'
            ).trim().equals(name, ignoreCase = true)
        }?.substringAfter(':')?.trim()
}

/**
 * A scriptable DIAL TV on loopback (remote-sender §3.10): answers the phone's M-SEARCH on the SSDP group with
 * [ssdpReply] and serves [description], [app] and [launch] as raw HTTP responses (so tests can send redirects, chunked
 * bodies, oversized or slow answers). Every socket comes from the `LanSockets` loopback test entry points.
 */
@OptIn(LoopbackForTestsOnly::class)
public class FakeDialScreen(
    public var friendlyName: String = "Fake TV",
    public var manufacturer: String = "Telvy",
) : Closeable {
    private val listener: LanTestListener = openLoopbackTestListener()
    private val receiver: LanDatagramSocket = openLoopbackSsdpReceiver()
    private val replier: LanDatagramSocket = openLoopbackTestSender()
    private val received = CopyOnWriteArrayList<RecordedDialRequest>()
    private val searches = CopyOnWriteArrayList<String>()

    public val port: Int get() = listener.localPort
    public val location: String get() = "http://127.0.0.1:$port/dd.xml"

    /** The SSDP replies to each M-SEARCH (raw); default: one valid DIAL reply pointing at [location]. */
    @Volatile
    public var ssdpReplies: () -> List<String> = { listOf(reply(location)) }

    /** Raw HTTP response of `GET /dd*` (any path starting with `/dd`). */
    @Volatile
    public var description: () -> String = {
        response(
            200,
            descriptionXml(),
            "Application-URL: http://127.0.0.1:$port/apps/"
        )
    }

    /** Raw HTTP response of `GET /apps/YouTube`. */
    @Volatile
    public var app: () -> String = { response(200, APP_XML) }

    /** Raw HTTP response of `POST /apps/YouTube` (the hook may also register the pairing code with a fake Lounge). */
    @Volatile
    public var launch: (RecordedDialRequest) -> String = {
        response(
            201,
            "",
            "Location: http://127.0.0.1:$port/apps/YouTube/run"
        )
    }

    /** Delay before any HTTP response is written. */
    @Volatile
    public var responseDelayMs: Long = 0

    public val requests: List<RecordedDialRequest> get() = received.toList()
    public val mSearches: List<String> get() = searches.toList()

    init {
        thread(isDaemon = true, name = "FakeDialScreen-ssdp") { serveSsdp() }
        thread(isDaemon = true, name = "FakeDialScreen-http") { serveHttp() }
    }

    override fun close() {
        listener.close()
        receiver.close()
        replier.close()
    }

    public fun descriptionXml(name: String = friendlyName, extra: String = ""): String = """
        <?xml version="1.0" encoding="utf-8"?>
        <root xmlns="urn:schemas-upnp-org:device-1-0">
          <device>
            <deviceType>urn:dial-multiscreen-org:device:dial:1</deviceType>
            <friendlyName>$name</friendlyName>
            <manufacturer>$manufacturer</manufacturer>
            <modelName>Model</modelName>
            $extra
          </device>
        </root>
    """.trimIndent()

    private fun serveSsdp() {
        val buffer = ByteArray(SSDP_BUFFER_SIZE)
        while (!receiver.isClosed) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                receiver.receive(packet)
            } catch (_: IOException) {
                return
            }
            searches += String(packet.data, 0, packet.length, Charsets.UTF_8)
            ssdpReplies().forEach { text ->
                val bytes = text.toByteArray(Charsets.UTF_8)
                try {
                    replier.send(DatagramPacket(bytes, bytes.size, packet.address, packet.port))
                } catch (_: IOException) {
                    return
                }
            }
        }
    }

    private fun serveHttp() {
        while (true) {
            val connection = try {
                listener.accept()
            } catch (_: IOException) {
                return
            }
            thread(isDaemon = true) { connection.use { handle(it) } }
        }
    }

    @Suppress("CyclomaticComplexMethod")
    private fun handle(connection: LanTestConnection) {
        try {
            connection.setTimeout(CONNECTION_TIMEOUT_MS)
            val head = readHead(connection) ?: return
            val lines = head.split("\r\n")
            val headers = lines.drop(1).filter { it.isNotEmpty() }
            val length = headers.firstOrNull { it.lowercase().startsWith("content-length:") }
                ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
            val body = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = connection.input.read(body, read, length - read)
                if (n < 0) break
                read += n
            }
            val request = RecordedDialRequest(lines.first(), headers, String(body, 0, read, Charsets.UTF_8))
            received += request
            val path = request.requestLine.split(' ').getOrNull(1)
            val method = request.requestLine.substringBefore(' ')
            val answer = when {
                path != null && path.startsWith("/dd") -> description()
                path == "/apps/YouTube" && method == "GET" -> app()
                path == "/apps/YouTube" && method == "POST" -> launch(request)
                else -> response(HTTP_NOT_FOUND, "")
            }
            if (responseDelayMs > 0) Thread.sleep(responseDelayMs)
            connection.output.write(answer.toByteArray(Charsets.UTF_8))
            connection.output.flush()
        } catch (_: IOException) {
            // The client gave up (timeouts in tests).
        }
    }

    private fun readHead(connection: LanTestConnection): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = connection.input.read()
            if (b < 0) return null
            out.write(b)
            val bytes = out.toByteArray()
            val n = bytes.size
            val end = HEAD_TERMINATOR.size
            if (n >= end && HEAD_TERMINATOR.indices.all { bytes[n - end + it] == HEAD_TERMINATOR[it] }) {
                return String(bytes, 0, n - end, Charsets.UTF_8)
            }
        }
    }

    public companion object {
        private const val CR: Byte = 13
        private const val LF: Byte = 10
        private val HEAD_TERMINATOR = byteArrayOf(CR, LF, CR, LF)
        private const val SSDP_BUFFER_SIZE = 4096
        private const val CONNECTION_TIMEOUT_MS = 10_000
        private const val HTTP_NOT_FOUND = 404
        public const val DIAL_ST: String = "urn:dial-multiscreen-org:service:dial:1"

        public val APP_XML: String = """
            <?xml version="1.0" encoding="utf-8"?>
            <service xmlns="urn:dial-multiscreen-org:schemas:dial" dialVer="2.1">
              <name>YouTube</name>
              <state>running</state>
            </service>
        """.trimIndent()

        public fun reply(location: String, st: String = DIAL_ST, startLine: String = "HTTP/1.1 200 OK"): String =
            "$startLine\r\nCACHE-CONTROL: max-age=1800\r\nEXT:\r\nLOCATION: $location\r\nST: $st\r\n" +
                "USN: uuid:0f1e2d3c-4b5a-4968-8776-5a4b3c2d1e0f::$st\r\n\r\n"

        public fun response(status: Int, body: String, vararg headers: String): String {
            val bytes = body.toByteArray(Charsets.UTF_8)
            return buildString {
                append("HTTP/1.1 $status X\r\n")
                headers.forEach { append("$it\r\n") }
                append("Content-Type: text/xml\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
                append(body)
            }
        }
    }
}
