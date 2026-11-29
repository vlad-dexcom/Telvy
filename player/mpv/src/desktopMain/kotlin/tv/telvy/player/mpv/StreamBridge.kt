// detekt 1.23 resolves types with its Kotlin 2.0 frontend and misreads `?: return`, `synchronized` and
// inline suspend calls (false UnreachableCode/RedundantSuspendModifier).
@file:Suppress("UnreachableCode", "RedundantSuspendModifier")

package tv.telvy.player.mpv

import com.sun.jna.Pointer
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.contentLength
import io.ktor.utils.io.discard
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.io.readByteArray
import tv.telvy.core.common.Log
import tv.telvy.core.network.HttpsOnly
import tv.telvy.player.api.PlaybackItem
import tv.telvy.player.api.PlayerError
import tv.telvy.player.api.RequestHeaderPolicy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Receives every media request the bridge sends (URL + headers), including each redirect hop (player-api AC-38). */
internal fun interface RequestRecorder {
    fun record(url: String, headers: Map<String, String>)
}

/**
 * The `telvy://` stream protocol (spec §3.3): mpv only ever sees `telvy://<kind>/<n>`; Kotlin fetches the real URL
 * with the core:network client in bounded `Range` chunks, deciding headers per request and redirect hop with
 * [RequestHeaderPolicy], following ≤ [MAX_REDIRECTS] https-only redirects itself.
 *
 * mpv calls the callbacks on its demuxer threads, where blocking is expected. All callbacks are strongly referenced
 * by this object for the controller's lifetime (AC-20).
 */
internal class StreamBridge(
    httpClient: HttpClient,
    private val io: CoroutineDispatcher,
    private val recorder: RequestRecorder,
    /** First fatal fetch failure of a registered stream, already mapped to a [PlayerError]. */
    private val onFailure: (PlayerError) -> Unit,
    private val chunkSize: Long = DEFAULT_CHUNK,
    /** Telvy's User-Agent, sent unless [RequestHeaderPolicy] supplies the item's own. */
    private val userAgent: String = DefaultUserAgent,
) {
    // core:network's client installs HttpRedirect explicitly, which `config { followRedirects = false }` would keep, so
    // the bridge builds its own client on the same engine (same TLS/system trust) with the HTTPS-only plugin, no
    // redirect following, no default headers and no retries: every hop and header is decided here.
    private val client = HttpClient(httpClient.engine) {
        install(HttpsOnly)
        install(HttpTimeout) {
            connectTimeoutMillis = CONNECT_TIMEOUT_MS
            socketTimeoutMillis = SOCKET_TIMEOUT_MS
        }
        followRedirects = false
        expectSuccess = false
    }
    private val counter = AtomicLong()
    private val sources = ConcurrentHashMap<String, Source>()
    private val open = ConcurrentHashMap<Long, Reader>()
    private val cookies = AtomicLong()

    private class Source(val url: String, val item: PlaybackItem)

    /** Registers [url] and returns the opaque `telvy://<kind>/<n>` URI handed to mpv. */
    fun register(kind: Char, url: String, item: PlaybackItem): String {
        val uri = "$PROTOCOL://$kind/${counter.incrementAndGet()}"
        sources[uri] = Source(url, item)
        return uri
    }

    /** Forgets all registered URLs (new load) and cancels in-flight requests. */
    fun reset() {
        sources.clear()
        open.values.forEach { it.cancel() }
    }

    val openStreams: Int get() = open.size

    /** Closes the bridge's own client (the shared engine stays open: it belongs to core:network). */
    fun close() {
        reset()
        client.close()
    }

    // --- mpv callbacks (strong references) ---

    val openFn = MpvLib.StreamOpenFn { _, uri, infoPtr ->
        val source = sources[uri] ?: return@StreamOpenFn MPV_ERROR_LOADING_FAILED
        val id = cookies.incrementAndGet()
        open[id] = Reader(source)
        MpvStreamCbInfo(infoPtr).apply {
            cookie = Pointer(id)
            readFn = this@StreamBridge.readFn
            seekFn = this@StreamBridge.seekFn
            sizeFn = this@StreamBridge.sizeFn
            closeFn = this@StreamBridge.closeFn
            cancelFn = this@StreamBridge.cancelFn
            write()
        }
        0
    }

    private val readFn = MpvLib.StreamReadFn { cookie, buf, nbytes -> reader(cookie)?.read(buf, nbytes) ?: -1 }
    private val seekFn = MpvLib.StreamSeekFn { cookie, offset -> reader(cookie)?.seek(offset) ?: -1 }
    private val sizeFn = MpvLib.StreamSizeFn { cookie -> reader(cookie)?.size() ?: MPV_ERROR_UNSUPPORTED.toLong() }
    private val closeFn = MpvLib.StreamCloseFn { cookie -> open.remove(Pointer.nativeValue(cookie))?.cancel() }
    private val cancelFn = MpvLib.StreamCancelFn { cookie -> reader(cookie)?.cancel() }

    private fun reader(cookie: Pointer?): Reader? = cookie?.let { open[Pointer.nativeValue(it)] }

    fun install(handle: MpvHandle) {
        check(handle.lib.mpv_stream_cb_add_ro(handle.ctx, PROTOCOL, null, openFn) >= 0) { "stream_cb_add_ro failed" }
    }

    private inner class Reader(private val source: Source) {
        private var position = 0L
        private var total: Long? = null
        private var buffer = ByteArray(0)
        private var bufferStart = 0L

        @Volatile
        private var cancelled = false

        /** A failed stream never retries the network (the controller is already in Error). */
        @Volatile
        private var failed = false

        @Volatile
        private var inFlight: Job? = null

        fun cancel() {
            cancelled = true
            inFlight?.cancel()
        }

        fun size(): Long = total ?: run {
            if (fill(0) == FillResult.Failed) return MPV_ERROR_UNSUPPORTED.toLong()
            total ?: MPV_ERROR_UNSUPPORTED.toLong()
        }

        fun seek(offset: Long): Long {
            val known = total
            if (offset < 0 || (known != null && offset > known)) return -1
            position = offset
            cancelled = false
            return offset
        }

        @Suppress("ReturnCount") // guard clauses
        fun read(buf: Pointer, nbytes: Long): Long {
            if (nbytes <= 0) return 0
            if (position !in bufferStart until bufferStart + buffer.size) {
                when (fill(position)) {
                    FillResult.Eof -> return 0
                    FillResult.Failed -> return -1
                    FillResult.Ok -> Unit
                }
            }
            val offset = (position - bufferStart).toInt()
            val count = minOf(nbytes, (buffer.size - offset).toLong()).toInt()
            buf.write(0, buffer, offset, count)
            position += count
            return count.toLong()
        }

        @Suppress("ReturnCount") // guard clauses
        private fun fill(from: Long): FillResult {
            val known = total
            if (known != null && from >= known) return FillResult.Eof
            if (cancelled || failed) return FillResult.Failed
            val end = (from + chunkSize - 1).let { if (known != null) minOf(it, known - 1) else it }
            return try {
                val chunk = runBlocking(io) {
                    val job = async { fetch(from, end) }
                    inFlight = job
                    job.await()
                }
                inFlight = null
                when (chunk) {
                    null -> FillResult.Eof
                    else -> {
                        buffer = chunk
                        bufferStart = from
                        if (chunk.isEmpty()) FillResult.Eof else FillResult.Ok
                    }
                }
            } catch (e: CancellationException) {
                Log.d(LogTag) { "stream read cancelled: ${e.javaClass.simpleName}" }
                FillResult.Failed
            } catch (e: BridgeException) {
                failed = true
                onFailure(e.error)
                FillResult.Failed
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                // IO failures of any kind (connection reset, timeouts, TLS, cleartext redirect) end as Network.
                failed = true
                onFailure(PlayerError.Network(e.javaClass.simpleName))
                FillResult.Failed
            }
        }

        /** One bounded range request, following redirects by hand; null = range not satisfiable (EOF). */
        @Suppress("CyclomaticComplexMethod", "ThrowsCount") // one branch per HTTP outcome of §3.3
        private suspend fun fetch(from: Long, to: Long): ByteArray? {
            var url = source.url
            repeat(MAX_REDIRECTS + 1) {
                if (URLBuilder(url).build().protocol != URLProtocol.HTTPS) {
                    throw BridgeException(PlayerError.Network("redirect to a non-https URL"))
                }
                val headers = RequestHeaderPolicy.headersFor(source.item, url)
                val range = "bytes=$from-$to"
                recorder.record(url, headers + (HttpHeaders.Range to range))
                val response = client.get(url) {
                    if (headers.keys.none { it.equals(HttpHeaders.UserAgent, ignoreCase = true) }) {
                        header(HttpHeaders.UserAgent, userAgent)
                    }
                    headers.forEach { (name, value) -> header(name, value) }
                    header(HttpHeaders.Range, range)
                }
                val status = response.status
                when {
                    status.value in REDIRECTS -> {
                        val location = response.headers[HttpHeaders.Location]
                            ?: throw BridgeException(PlayerError.Network("redirect without location"))
                        // RFC 3986 resolution (URLBuilder.takeFrom would keep the old query parameters).
                        url = runCatching { java.net.URI(url).resolve(location).toString() }
                            .getOrElse { throw BridgeException(PlayerError.Network("invalid redirect")) }
                    }
                    status == HttpStatusCode.Forbidden || status == HttpStatusCode.Gone ->
                        throw BridgeException(PlayerError.SourceExpired("HTTP ${status.value}"))
                    status == HttpStatusCode.RequestedRangeNotSatisfiable -> return null
                    status == HttpStatusCode.PartialContent || status == HttpStatusCode.OK -> {
                        val channel = response.bodyAsChannel()
                        val length = to - from + 1
                        total = totalLength(response.headers[HttpHeaders.ContentRange])
                            ?: response.contentLength()?.takeIf { status == HttpStatusCode.OK }
                            ?: total
                        // A server ignoring Range sends the whole file: skip to the window. Never buffer more than
                        // one chunk, whatever the server sends.
                        if (status == HttpStatusCode.OK && from > 0) channel.discard(from)
                        val body = channel.readBuffer(length).readByteArray()
                        channel.cancel(null)
                        if (total == null && status == HttpStatusCode.OK && body.size < length) total = from + body.size
                        return body
                    }
                    else -> throw BridgeException(PlayerError.Network("HTTP ${status.value}"))
                }
            }
            throw BridgeException(PlayerError.Network("too many redirects"))
        }
    }

    private enum class FillResult { Ok, Eof, Failed }

    private class BridgeException(val error: PlayerError) : Exception(error.detail)

    companion object {
        const val PROTOCOL: String = "telvy"

        /** googlevideo throttles unbounded requests; every request carries a bounded Range ≤ 10 MiB (§3.3). */
        const val MAX_CHUNK: Long = 10L * 1024 * 1024
        const val DEFAULT_CHUNK: Long = 4L * 1024 * 1024
        const val MAX_REDIRECTS: Int = 5
        private const val MPV_ERROR_LOADING_FAILED = -13
        private const val MPV_ERROR_UNSUPPORTED = -18
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)
        private const val CONNECT_TIMEOUT_MS = 15_000L
        private const val SOCKET_TIMEOUT_MS = 30_000L

        fun totalLength(contentRange: String?): Long? =
            contentRange?.substringAfterLast('/')?.trim()?.toLongOrNull()
    }
}
