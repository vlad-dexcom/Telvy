package tv.telvy.data.ryd

import io.ktor.client.HttpClient
import io.ktor.client.request.parameter
import io.ktor.http.HttpMethod
import io.ktor.http.URLProtocol
import io.ktor.http.path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.model.VideoId
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.Settings
import tv.telvy.data.thirdparty.api.DislikeSource
import tv.telvy.data.thirdparty.api.VideoVotes
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

/**
 * Return YouTube Dislike votes (spec §3.4). RYD has no hash-prefix endpoint, so this is the only lookup that sends the
 * full video ID; it is off by default. [httpClient] is invoked lazily on the first enabled request, on
 * [DispatcherProvider.io]; it must return the client of [createRydHttpClient]. [scope] observes the toggle so that
 * turning RYD off clears the cache.
 */
public class RydService(
    httpClient: () -> HttpClient,
    private val settings: Settings,
    private val dispatchers: DispatcherProvider,
    clock: Clock,
    scope: CoroutineScope,
) : DislikeSource {
    private val client by lazy(httpClient)
    private val cache = MemoryCache<VideoId, VideoVotes?>(CACHE_TTL, CACHE_ENTRIES, clock)
    private val rateLimit = RateLimit(clock)

    init {
        scope.launch {
            settings.observe(AppSettings.ReturnDislikeEnabled).collect { if (!it) cache.clear() }
        }
    }

    override suspend fun votes(videoId: VideoId): VideoVotes? {
        if (!settings.get(AppSettings.ReturnDislikeEnabled) || rateLimit.isLimited()) return null
        return cache.get(videoId) { fetch(videoId) }
    }

    @Suppress("TooGenericExceptionCaught") // never throws (spec §3.1)
    private suspend fun fetch(videoId: VideoId): MemoryCache.Loaded<VideoVotes?> = try {
        withContext(dispatchers.io) {
            val reply = client.exchange(MAX_BODY_BYTES) {
                method = HttpMethod.Get
                url {
                    protocol = URLProtocol.HTTPS
                    host = RYD_HOST
                    path("votes")
                }
                parameter("videoId", videoId.value)
            }
            when (reply.status) {
                in HTTP_OK -> parseVotes(videoId, checkNotNull(reply.body))
                HTTP_BAD_REQUEST, HTTP_NOT_FOUND -> MemoryCache.Loaded(null, cache = true)
                HTTP_TOO_MANY_REQUESTS -> {
                    rateLimit.onTooManyRequests(reply.retryAfter)
                    Log.w(TAG) { "RYD rate limited" }
                    MemoryCache.Loaded(null, cache = false)
                }
                else -> {
                    Log.w(TAG) { "RYD lookup failed: HTTP ${reply.status}" }
                    MemoryCache.Loaded(null, cache = false)
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG) { "RYD lookup failed: ${e::class.simpleName}" }
        MemoryCache.Loaded(null, cache = false)
    }

    /** A `deleted` video is a valid answer (cached); an ID mismatch or invalid counts are failures (not cached). */
    @Suppress("ReturnCount")
    private fun parseVotes(videoId: VideoId, body: String): MemoryCache.Loaded<VideoVotes?> {
        val obj = Json.parseToJsonElement(body) as? JsonObject ?: return invalid()
        val id = (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (id != videoId.value) return invalid()
        if ((obj["deleted"] as? JsonPrimitive)?.booleanOrNull == true) return MemoryCache.Loaded(null, cache = true)
        val dislikes = obj.count("dislikes")?.takeIf { it >= 0 } ?: return invalid()
        val likes = obj.count("likes")?.takeIf { it >= 0 }
        return MemoryCache.Loaded(VideoVotes(videoId, likes, dislikes), cache = true)
    }

    private fun invalid(): MemoryCache.Loaded<VideoVotes?> {
        Log.w(TAG) { "RYD lookup failed: invalid response" }
        return MemoryCache.Loaded(null, cache = false)
    }

    private fun JsonObject.count(name: String): Long? =
        (this[name] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull

    private companion object {
        const val TAG = "RYD"
        const val MAX_BODY_BYTES = 16L * 1024
        const val CACHE_ENTRIES = 64
        const val HTTP_BAD_REQUEST = 400
        const val HTTP_NOT_FOUND = 404
        const val HTTP_TOO_MANY_REQUESTS = 429
        val HTTP_OK = 200..299
        val CACHE_TTL = 10.minutes
    }
}
