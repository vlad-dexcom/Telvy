package tv.telvy.data.remote

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/** Device facts served over DIAL (§3.6). The UDN is a separate random UUID, unlinkable to the Lounge identity. */
internal class DialDevice(val friendlyName: String, val udn: String)

/** A parsed request, after every §3.6 limit passed. */
internal class DialRequest(val method: String, val path: String, val headers: Map<String, String>, val body: ByteArray)

internal class DialResponse(
    val status: Int,
    val reason: String,
    val headers: List<Pair<String, String>>,
    val body: String,
)

/** Thrown when a request violates a §3.6 limit; the connection gets [status] (or nothing, when null) and is closed. */
internal class DialLimitException(val status: Int?) : Exception("DIAL request rejected")

/**
 * Minimal HTTP/1.1 DIAL server (§3.6, §7 decision 3): `GET /dd.xml`, `GET /apps/YouTube`, `POST /apps/YouTube`,
 * `DELETE /apps/YouTube/run`. One request per connection, `Connection: close`, strict size/time/concurrency limits,
 * same-subnet peers only, `Host`/`Origin` checks, per-source rate limits, no CORS headers.
 */
internal class DialHttpServer(
    private val device: DialDevice,
    private val lanAddresses: List<LanAddress>,
    private val dispatcher: CoroutineDispatcher,
    clock: Clock,
    private val onLaunch: suspend (String) -> DialLaunchResult,
) {
    private val active = AtomicInteger(0)
    private val perSource = WindowLimiter<String>(RemoteLimits.HTTP_PER_SOURCE, clock)

    /** Accepts on [server] until it is closed or the scope is cancelled. */
    @Suppress("LoopWithTooManyJumpStatements")
    suspend fun serve(scope: CoroutineScope, server: LanListener, listener: LanAddress) {
        val hostHeader = "${listener.address.hostAddress}:${server.localPort}"
        while (scope.isActive && !server.isClosed) {
            val socket = try {
                runInterruptible(dispatcher) { server.accept() }
            } catch (_: IOException) {
                break
            }
            // Peer filter (§3.6): only same-subnet sources; then at most MAX_CONNECTIONS at once.
            if (lanAddresses.none { it.contains(socket.inetAddress) }) {
                socket.closeQuietly()
                continue
            }
            if (active.incrementAndGet() > MAX_CONNECTIONS) {
                active.decrementAndGet()
                socket.closeQuietly()
                continue
            }
            scope.launch(dispatcher) {
                try {
                    handle(socket, hostHeader)
                } finally {
                    socket.closeQuietly()
                    active.decrementAndGet()
                }
            }
        }
    }

    private suspend fun handle(socket: Socket, hostHeader: String): Unit = coroutineScope {
        val watchdog = launch {
            delay(REQUEST_TIMEOUT)
            socket.closeQuietly()
        }
        try {
            val source = socket.inetAddress.hostAddress.orEmpty()
            val allowed = synchronized(perSource) { perSource.tryAcquire(source) }
            val response = try {
                val request = runInterruptible(dispatcher) {
                    socket.soTimeout = REQUEST_TIMEOUT.inWholeMilliseconds.toInt()
                    readRequest(socket.getInputStream())
                }
                if (!allowed) status(TOO_MANY, "Too Many Requests") else respond(request, hostHeader)
            } catch (e: DialLimitException) {
                e.status?.let { status(it, "Bad Request") }
            } catch (_: SocketTimeoutException) {
                null
            } catch (_: IOException) {
                null
            }
            if (response != null) {
                withTimeoutOrNull(REQUEST_TIMEOUT) {
                    runInterruptible(dispatcher) { write(socket, response) }
                }
            }
        } finally {
            watchdog.cancel()
        }
    }

    @Suppress("ReturnCount")
    private suspend fun respond(request: DialRequest, hostHeader: String): DialResponse {
        if (request.headers["host"] != hostHeader) return status(FORBIDDEN, "Forbidden")
        val origin = request.headers["origin"]
        if (origin != null && origin !in AllowedOrigins) return status(FORBIDDEN, "Forbidden")
        if (request.method == "OPTIONS") return status(FORBIDDEN, "Forbidden")
        val base = "http://$hostHeader"
        return when (request.path) {
            "/dd.xml" -> if (request.method == "GET") deviceDescription(base) else notAllowed()
            APP_PATH -> when (request.method) {
                "GET" -> xml(OK, "OK", appDescription())
                "POST" -> launch(request, base)
                else -> notAllowed()
            }
            "$APP_PATH/run" -> if (request.method == "DELETE") status(OK, "OK") else notAllowed()
            else -> status(NOT_FOUND, "Not Found")
        }
    }

    @Suppress("ReturnCount")
    private suspend fun launch(request: DialRequest, base: String): DialResponse {
        val contentType = request.headers["content-type"]?.substringBefore(';')?.trim()?.lowercase()
        if (contentType != null && contentType != FORM) return status(BAD_REQUEST, "Bad Request")
        val code = formField(request.body.decodeToString(), "pairingCode")
        if (code == null || !Validation.isPairingCode(code)) return status(BAD_REQUEST, "Bad Request")
        return when (onLaunch(code)) {
            DialLaunchResult.Created -> DialResponse(
                CREATED,
                "Created",
                listOf("Location" to "$base$APP_PATH/run", "Content-Type" to "text/plain"),
                "",
            )
            DialLaunchResult.RateLimited -> status(TOO_MANY, "Too Many Requests")
            DialLaunchResult.Rejected -> status(BAD_REQUEST, "Bad Request")
        }
    }

    private fun deviceDescription(base: String): DialResponse {
        val body = """
            <?xml version="1.0" encoding="utf-8"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <specVersion><major>1</major><minor>0</minor></specVersion>
              <device>
                <deviceType>urn:dial-multiscreen-org:device:dial:1</deviceType>
                <friendlyName>${escapeXml(device.friendlyName)}</friendlyName>
                <manufacturer>Telvy</manufacturer>
                <modelName>Telvy</modelName>
                <UDN>uuid:${escapeXml(device.udn)}</UDN>
              </device>
            </root>
        """.trimIndent()
        return xml(OK, "OK", body, listOf("Application-URL" to "$base/apps/"))
    }

    private fun appDescription(): String = """
        <?xml version="1.0" encoding="utf-8"?>
        <service xmlns="urn:dial-multiscreen-org:schemas:dial" dialVer="2.1">
          <name>YouTube</name>
          <options allowStop="false"/>
          <state>running</state>
        </service>
    """.trimIndent()

    private fun xml(status: Int, reason: String, body: String, extra: List<Pair<String, String>> = emptyList()) =
        DialResponse(status, reason, extra + ("Content-Type" to "text/xml; charset=utf-8"), body)

    private fun status(code: Int, reason: String) =
        DialResponse(code, reason, listOf("Content-Type" to "text/plain"), "")

    private fun notAllowed() = status(BAD_METHOD, "Method Not Allowed")

    private fun write(socket: Socket, response: DialResponse) {
        val body = response.body.encodeToByteArray()
        val head = buildString {
            append("HTTP/1.1 ${response.status} ${response.reason}\r\n")
            response.headers.forEach { (k, v) -> append("$k: $v\r\n") }
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n")
            append("Cache-Control: no-store\r\n\r\n")
        }
        socket.getOutputStream().apply {
            write(head.encodeToByteArray())
            write(body)
            flush()
        }
    }

    companion object {
        const val MAX_CONNECTIONS: Int = 4
        const val MAX_REQUEST_LINE: Int = 1024
        const val MAX_HEADER_BYTES: Int = 8 * 1024
        const val MAX_HEADER_LINES: Int = 32
        const val MAX_BODY: Int = 4 * 1024
        val REQUEST_TIMEOUT = 5.seconds
        const val APP_PATH: String = "/apps/YouTube"
        private const val FORM = "application/x-www-form-urlencoded"
        private const val OK = 200
        private const val CREATED = 201
        private const val BAD_REQUEST = 400
        private const val FORBIDDEN = 403
        private const val NOT_FOUND = 404
        private const val BAD_METHOD = 405
        private const val TOO_LARGE = 413
        private const val EXPECTATION_FAILED = 417
        private const val TOO_MANY = 429
        private const val HEADERS_TOO_LARGE = 431
        private const val LENGTH_REQUIRED = 411
        private const val VERSION = 505
        private const val REQUEST_LINE_PARTS = 3
        private const val MAX_LENGTH_DIGITS = 5
        private const val CR = '\r'.code
        private const val LF = '\n'.code

        /** §3.6 / §7 decision 5 (a constant; changes need a spec update). */
        val AllowedOrigins: Set<String> = setOf(
            "https://www.youtube.com",
            "package:com.google.android.youtube",
            "package:com.google.ios.youtube",
        )

        private val Methods = setOf("GET", "POST", "DELETE", "OPTIONS", "HEAD", "PUT", "PATCH")
        private val Token = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")

        /** Reads one request with the §3.6 limits (blocking; the caller bounds the total time). */
        @Suppress("CyclomaticComplexMethod", "ThrowsCount")
        fun readRequest(input: InputStream): DialRequest {
            val requestLine = readLine(input, MAX_REQUEST_LINE) ?: throw DialLimitException(null)
            val parts = requestLine.split(' ')
            val malformed = parts.size != REQUEST_LINE_PARTS || parts[0] !in Methods || !parts[1].startsWith("/")
            if (malformed) throw DialLimitException(BAD_REQUEST)
            if (parts[2] != "HTTP/1.1" && parts[2] != "HTTP/1.0") throw DialLimitException(VERSION)
            val headers = mutableMapOf<String, String>()
            var headerBytes = 0
            var lines = 0
            while (true) {
                val line = readLine(input, MAX_HEADER_BYTES - headerBytes)
                    ?: throw DialLimitException(HEADERS_TOO_LARGE)
                if (line.isEmpty()) break
                headerBytes += line.length + 2
                if (++lines > MAX_HEADER_LINES) throw DialLimitException(HEADERS_TOO_LARGE)
                val colon = line.indexOf(':')
                val name = if (colon > 0) line.substring(0, colon) else ""
                if (!Token.matches(name)) throw DialLimitException(BAD_REQUEST)
                val key = name.lowercase()
                if (key in headers) throw DialLimitException(BAD_REQUEST)
                headers[key] = line.substring(colon + 1).trim()
            }
            if ("transfer-encoding" in headers) throw DialLimitException(BAD_REQUEST)
            if ("expect" in headers) throw DialLimitException(EXPECTATION_FAILED)
            val length = headers["content-length"]?.let { value ->
                value.takeIf { v -> v.length <= MAX_LENGTH_DIGITS && v.all { it in '0'..'9' } }?.toInt()
                    ?: throw DialLimitException(BAD_REQUEST)
            }
            if (parts[0] == "POST" && length == null) throw DialLimitException(LENGTH_REQUIRED)
            if (length != null && length > MAX_BODY) throw DialLimitException(TOO_LARGE)
            val body = ByteArray(length ?: 0)
            var read = 0
            while (read < body.size) {
                val n = input.read(body, read, body.size - read)
                if (n < 0) throw DialLimitException(null)
                read += n
            }
            return DialRequest(parts[0], parts[1].substringBefore('?'), headers, body)
        }

        /** A CRLF- (or LF-) terminated ASCII line of at most [max] bytes; null if longer or the stream ends. */
        @Suppress("ReturnCount")
        private fun readLine(input: InputStream, max: Int): String? {
            val out = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) return null
                if (b == LF) break
                if (b != CR) {
                    if (b < ' '.code && b != '\t'.code || b > '~'.code) return null
                    out.write(b)
                }
                if (out.size() > max) return null
            }
            return out.toString(Charsets.US_ASCII.name())
        }

        fun formField(body: String, name: String): String? = body.split('&').firstNotNullOfOrNull { pair ->
            val key = pair.substringBefore('=')
            if (key == name) {
                try {
                    URLDecoder.decode(pair.substringAfter('=', ""), Charsets.UTF_8.name())
                } catch (_: IllegalArgumentException) {
                    null
                }
            } else {
                null
            }
        }

        fun escapeXml(text: String): String = buildString {
            text.forEach { c ->
                when (c) {
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '&' -> append("&amp;")
                    '"' -> append("&quot;")
                    '\'' -> append("&apos;")
                    else -> append(c)
                }
            }
        }
    }
}

internal fun java.io.Closeable.closeQuietly() {
    try {
        close()
    } catch (_: IOException) {
        // Nothing to do: the socket is being discarded.
    }
}
