package tv.telvy.data.remote.sender

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import tv.telvy.data.remote.LanAddress
import tv.telvy.data.remote.LanSockets
import tv.telvy.data.remote.closeQuietly
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** A DIAL response within the §3.4 limits. Header names are lowercase. */
internal class DialHttpResponse(val status: Int, val headers: Map<String, String>, val body: String)

/** The response broke a §3.4 limit (size, framing, chunked encoding) or the peer is not allowed. */
internal class DialClientException(message: String) : IOException(message)

/**
 * Hand-written, outbound-only HTTP/1.1 client for DIAL (remote-sender §3.4): only `http://` to a validated
 * same-subnet IPv4 peer, from a socket bound to the LAN address; `Host`, `Connection: close`, `User-Agent: Telvy`, and
 * for POST a form body; never cookies, `Origin` or `Authorization`. Limits: connect 3 s, whole response 5 s, status
 * line ≤ 1 KiB, headers ≤ 8 KiB / 32 lines, body ≤ 16 KiB (`Content-Length` or close); no chunked encoding, no
 * redirects (a `3xx` is returned as is and treated as "not a TV" by the caller).
 */
internal class DialHttpClient(
    private val sockets: LanSockets,
    private val dispatcher: CoroutineDispatcher,
) {
    suspend fun get(lan: LanAddress, location: DialLocation): DialHttpResponse = request(lan, location, "GET", null)

    suspend fun postForm(lan: LanAddress, location: DialLocation, body: String): DialHttpResponse =
        request(lan, location, "POST", body)

    private suspend fun request(
        lan: LanAddress,
        target: DialLocation,
        method: String,
        body: String?,
    ): DialHttpResponse {
        if (!lan.contains(target.address)) throw DialClientException("Peer outside the LAN")
        val socket = sockets.dialClient(lan.address)
        try {
            // A blocking socket read ignores interruption: the watchdog closes the socket after the 5 s limit. Both
            // run on [dispatcher], so the limit is in that dispatcher's time, not the caller's.
            return withContext(dispatcher) {
                val watchdog = launch {
                    delay(RESPONSE_TIMEOUT)
                    socket.closeQuietly()
                }
                try {
                    runInterruptible(dispatcher) {
                        socket.connect(InetSocketAddress(target.address, target.port), CONNECT_TIMEOUT_MS)
                        socket.setTimeout(READ_TIMEOUT_MS)
                        val bytes = body?.encodeToByteArray()
                        val head = buildString {
                            append("$method ${target.path} HTTP/1.1\r\n")
                            append("Host: ${target.key}\r\n")
                            append("Connection: close\r\n")
                            append("User-Agent: Telvy\r\n")
                            if (bytes != null) {
                                append("Content-Type: application/x-www-form-urlencoded\r\n")
                                append("Content-Length: ${bytes.size}\r\n")
                            }
                            append("\r\n")
                        }
                        socket.output.write(head.encodeToByteArray())
                        bytes?.let { socket.output.write(it) }
                        socket.output.flush()
                        read(socket.input)
                    }
                } finally {
                    watchdog.cancel()
                }
            }
        } finally {
            socket.closeQuietly()
        }
    }

    @Suppress("ThrowsCount", "CyclomaticComplexMethod")
    private fun read(input: InputStream): DialHttpResponse {
        val statusLine = readLine(input, MAX_STATUS_LINE) ?: throw DialClientException("No status line")
        val parts = statusLine.split(' ', limit = 3)
        if (parts.size < 2 || (parts[0] != "HTTP/1.1" && parts[0] != "HTTP/1.0")) {
            throw DialClientException("Bad status line")
        }
        val status = parts[1].takeIf { it.length == STATUS_CODE_DIGITS && it.all(Char::isDigit) }?.toInt()
            ?: throw DialClientException("Bad status")
        val headers = mutableMapOf<String, String>()
        var headerBytes = 0
        var lines = 0
        while (true) {
            val line = readLine(input, MAX_HEADER_BYTES) ?: throw DialClientException("Headers ended early")
            if (line.isEmpty()) break
            headerBytes += line.length + 2
            if (++lines > MAX_HEADER_LINES || headerBytes > MAX_HEADER_BYTES) throw DialClientException("Headers")
            val colon = line.indexOf(':')
            if (colon <= 0) throw DialClientException("Bad header")
            headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        if (headers["transfer-encoding"] != null) throw DialClientException("Chunked encoding")
        val length = headers["content-length"]?.let { value ->
            value.takeIf { it.isNotEmpty() && it.length <= MAX_CONTENT_LENGTH_DIGITS && it.all(Char::isDigit) }?.toInt()
                ?: throw DialClientException("Bad Content-Length")
        }
        if (length != null && length > MAX_BODY) throw DialClientException("Body too large")
        val body = readBody(input, length)
        return DialHttpResponse(status, headers, body.decodeToString())
    }

    private fun readBody(input: InputStream, length: Int?): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER)
        while (length == null || out.size() < length) {
            val want = if (length == null) buffer.size else minOf(buffer.size, length - out.size())
            val n = input.read(buffer, 0, want)
            if (n < 0) break
            out.write(buffer, 0, n)
            if (out.size() > MAX_BODY) throw DialClientException("Body too large")
        }
        if (length != null && out.size() < length) throw DialClientException("Body shorter than its length")
        return out.toByteArray()
    }

    /** One CRLF (or LF) line of at most [max] bytes; null at end of stream before any byte. */
    private fun readLine(input: InputStream, max: Int): String? {
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (out.size() == 0) null else throw DialClientException("Line not terminated")
            if (b == LF) break
            if (b != CR) out.write(b)
            if (out.size() > max) throw DialClientException("Line too long")
        }
        return out.toString(Charsets.UTF_8.name())
    }

    companion object {
        const val MAX_STATUS_LINE: Int = 1024
        const val MAX_HEADER_BYTES: Int = 8 * 1024
        const val MAX_HEADER_LINES: Int = 32
        const val MAX_BODY: Int = 16 * 1024
        const val CONNECT_TIMEOUT_MS: Int = 3_000
        val RESPONSE_TIMEOUT: Duration = 5.seconds
        private const val READ_TIMEOUT_MS = 5_000
        private const val BUFFER = 4096
        private const val STATUS_CODE_DIGITS = 3
        private const val MAX_CONTENT_LENGTH_DIGITS = 6
        private const val CR = '\r'.code
        private const val LF = '\n'.code
    }
}
