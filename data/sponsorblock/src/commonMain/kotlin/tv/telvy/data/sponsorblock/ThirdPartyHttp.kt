package tv.telvy.data.sponsorblock

import io.ktor.client.HttpClient
import io.ktor.client.plugins.api.SendingRequest
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

// Internal HTTP helpers of this service (third-party spec §3.2). Each of the three service modules has its own copy on
// purpose, so that the modules stay independent.

internal class ThirdPartyHostPinConfig {
    var host: String = ""
}

/**
 * Spec §3.2 rule 2: fails any request whose host is not exactly the pinned host (or whose port is not the https
 * default), including every redirect hop, before the engine sees it.
 */
internal val ThirdPartyHostPin = createClientPlugin("ThirdPartyHostPin", ::ThirdPartyHostPinConfig) {
    val pinned = pluginConfig.host
    require(pinned.isNotEmpty()) { "ThirdPartyHostPin needs a host" }
    fun check(url: URLBuilder) {
        val defaultPort = url.port == 0 || url.port == URLProtocol.HTTPS.defaultPort
        if (url.host != pinned || url.protocol != URLProtocol.HTTPS || !defaultPort) throw ThirdPartyHostException()
    }
    onRequest { request, _ -> check(request.url) }
    on(SendingRequest) { request, _ -> check(request.url) }
}

/** A request to a host other than the pinned one. Not an IOException, so the core retry policy never repeats it. */
internal class ThirdPartyHostException : IllegalStateException("Request to a host that is not pinned")

/** A response body above the service's byte cap (spec §3.2 rule 3). */
internal class ResponseTooLargeException : IllegalStateException("Response body too large")

/** Status and (for 2xx, when requested) the size-capped body of one exchange. */
internal class HttpReply(val status: Int, val body: String?, val retryAfter: String?)

/** Executes the request built by [block]; reads the body of a 2xx response only if [maxBytes] > 0. */
internal suspend fun HttpClient.exchange(maxBytes: Long, block: HttpRequestBuilder.() -> Unit): HttpReply =
    prepareRequest(block).execute { response ->
        val ok = response.status.isSuccess()
        HttpReply(
            status = response.status.value,
            body = if (ok && maxBytes > 0) response.readLimited(maxBytes) else null,
            retryAfter = response.headers[HttpHeaders.RetryAfter],
        )
    }

private suspend fun HttpResponse.readLimited(maxBytes: Long): String {
    val declared = contentLength()
    if (declared != null && declared > maxBytes) throw ResponseTooLargeException()
    val channel = bodyAsChannel()
    val out = Buffer()
    val chunk = ByteArray(ChunkBytes)
    while (true) {
        val read = channel.readAvailable(chunk, 0, chunk.size)
        if (read == -1) break
        out.write(chunk, 0, read)
        if (out.size > maxBytes) throw ResponseTooLargeException()
    }
    return out.readByteArray().decodeToString()
}

private const val ChunkBytes = 16 * 1024

/** Spec §3.2 rule 4: HTTP 429 suspends the service for 60 s, or `Retry-After` seconds capped at 10 min. */
internal class RateLimit(private val clock: Clock) {
    @Volatile
    private var until: Instant? = null

    fun isLimited(): Boolean = until?.let { clock.now() < it } ?: false

    fun onTooManyRequests(retryAfter: String?) {
        val requested = retryAfter?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.seconds ?: DEFAULT_PAUSE
        until = clock.now() + minOf(requested, MAX_PAUSE)
    }

    private companion object {
        val DEFAULT_PAUSE = 60.seconds
        val MAX_PAUSE = 10.minutes
    }
}

/**
 * In-memory TTL + LRU cache with single-flight loading (spec §3.2 rule 7): concurrent [get]s of one key share one
 * [Loaded] call. Callers that join an in-flight load only wait for it. A failed load is not cached, and its exception
 * reaches every caller waiting for it. [clear] also discards loads that are still in flight.
 */
internal class MemoryCache<K : Any, V>(
    private val ttl: Duration,
    private val maxEntries: Int,
    private val clock: Clock,
) {
    /** Result of a load; [cache] = false for answers that must not be kept (errors mapped to "no data"). */
    class Loaded<V>(val value: V, val cache: Boolean)

    private class Entry<V>(val value: V, val expires: Instant)

    /** Tells waiters that the caller running the load was cancelled, so one of them loads again. */
    private class LoaderCancelled : Exception()

    private val mutex = Mutex()
    private val entries = LinkedHashMap<K, Entry<V>>()
    private val inFlight = HashMap<K, CompletableDeferred<V>>()
    private var generation = 0L

    suspend fun clear() {
        mutex.withLock {
            entries.clear()
            inFlight.clear()
            generation++
        }
    }

    @Suppress("ReturnCount")
    suspend fun get(key: K, load: suspend () -> Loaded<V>): V {
        while (true) {
            var loader = false
            var startedIn = 0L
            val pending = mutex.withLock {
                val entry = entries.remove(key)
                if (entry != null && clock.now() < entry.expires) {
                    entries[key] = entry // most recently used
                    return entry.value
                }
                inFlight[key] ?: CompletableDeferred<V>().also {
                    inFlight[key] = it
                    loader = true
                    startedIn = generation
                }
            }
            if (!loader) {
                try {
                    return pending.await()
                } catch (_: LoaderCancelled) {
                    continue
                }
            }
            return runLoad(key, pending, startedIn, load)
        }
    }

    private suspend fun runLoad(
        key: K,
        pending: CompletableDeferred<V>,
        startedIn: Long,
        load: suspend () -> Loaded<V>,
    ): V {
        val result = try {
            load()
        } catch (e: CancellationException) {
            abandon(key, pending, LoaderCancelled())
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Throwable, // handed to every waiter, then rethrown unchanged
        ) {
            abandon(key, pending, e)
            throw e
        }
        withContext(NonCancellable) {
            mutex.withLock {
                if (inFlight[key] === pending) inFlight.remove(key)
                if (result.cache && generation == startedIn) {
                    entries.remove(key)
                    entries[key] = Entry(result.value, clock.now() + ttl)
                    while (entries.size > maxEntries) entries.remove(entries.keys.first())
                }
            }
        }
        pending.complete(result.value)
        return result.value
    }

    private suspend fun abandon(key: K, pending: CompletableDeferred<V>, cause: Throwable) {
        withContext(NonCancellable) { mutex.withLock { if (inFlight[key] === pending) inFlight.remove(key) } }
        pending.completeExceptionally(cause)
    }
}
