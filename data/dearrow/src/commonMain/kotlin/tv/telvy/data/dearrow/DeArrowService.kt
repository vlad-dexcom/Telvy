package tv.telvy.data.dearrow

import io.ktor.client.HttpClient
import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.model.VideoId
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.Settings
import tv.telvy.data.thirdparty.api.BrandingSource
import tv.telvy.data.thirdparty.api.BrandingThumbnail
import tv.telvy.data.thirdparty.api.VideoBrandingData
import tv.telvy.data.thirdparty.api.VideoIdHash
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours

/**
 * DeArrow community titles and thumbnails by SHA-256 hash prefix (spec §3.5). [httpClient] is invoked lazily on the
 * first enabled request, on [DispatcherProvider.io]; it must return the client of [createDeArrowHttpClient]. [scope]
 * observes the toggles: turning DeArrow off clears the cache, and [thumbnailUrl] reads them without suspending
 * (fail-closed: null until the settings are loaded).
 */
public class DeArrowService(
    httpClient: () -> HttpClient,
    private val settings: Settings,
    private val dispatchers: DispatcherProvider,
    clock: Clock,
    scope: CoroutineScope,
) : BrandingSource {
    private val client by lazy(httpClient)
    private val cache = MemoryCache<String, Map<String, VideoBrandingData>?>(CACHE_TTL, CACHE_ENTRIES, clock)
    private val rateLimit = RateLimit(clock)

    /** Spec §3.2 rule 7: at most 4 lookups in the engine; callers sharing an in-flight lookup take no permit. */
    private val requests = Semaphore(MAX_CONCURRENT_REQUESTS)

    private val thumbnailsOn: StateFlow<Boolean> = combine(
        settings.observe(AppSettings.DeArrowEnabled),
        settings.observe(AppSettings.DeArrowThumbnailsEnabled),
    ) { enabled, thumbnails -> enabled && thumbnails }
        .stateIn(scope, SharingStarted.Eagerly, false)

    init {
        scope.launch {
            settings.observe(AppSettings.DeArrowEnabled).collect { if (!it) cache.clear() }
        }
    }

    override suspend fun branding(videoId: VideoId): VideoBrandingData? {
        if (!settings.get(AppSettings.DeArrowEnabled) || rateLimit.isLimited()) return null
        val prefix = VideoIdHash.prefix(videoId)
        return cache.get(prefix) { fetch(prefix) }?.get(videoId.value)
    }

    override fun thumbnailUrl(videoId: VideoId, frame: BrandingThumbnail.Frame): String? {
        if (!thumbnailsOn.value) return null
        return URLBuilder().apply {
            protocol = URLProtocol.HTTPS
            host = DEARROW_THUMB_HOST
            path("api", "v1", "getThumbnail")
            parameters.append("videoID", videoId.value)
            parameters.append("time", formatSeconds(frame.timestamp.inWholeMilliseconds))
            parameters.append("redirectUrl", "https://i.ytimg.com/vi/${videoId.value}/hqdefault.jpg")
        }.buildString()
    }

    @Suppress("TooGenericExceptionCaught") // never throws (spec §3.1)
    private suspend fun fetch(prefix: String): MemoryCache.Loaded<Map<String, VideoBrandingData>?> = try {
        requests.withPermit {
            withContext(dispatchers.io) {
                val reply = client.exchange(MAX_BODY_BYTES) {
                    method = HttpMethod.Get
                    url {
                        protocol = URLProtocol.HTTPS
                        host = DEARROW_HOST
                        path("api", "branding", prefix)
                    }
                }
                when (reply.status) {
                    in HTTP_OK -> MemoryCache.Loaded(BrandingParser.parseBucket(checkNotNull(reply.body)), cache = true)
                    HTTP_NOT_FOUND -> MemoryCache.Loaded(emptyMap(), cache = true)
                    HTTP_TOO_MANY_REQUESTS -> {
                        rateLimit.onTooManyRequests(reply.retryAfter)
                        Log.w(TAG) { "DeArrow rate limited" }
                        MemoryCache.Loaded(null, cache = false)
                    }
                    else -> {
                        Log.w(TAG) { "DeArrow lookup failed: HTTP ${reply.status}" }
                        MemoryCache.Loaded(null, cache = false)
                    }
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG) { "DeArrow lookup failed: ${e::class.simpleName}" }
        MemoryCache.Loaded(null, cache = false)
    }

    private companion object {
        const val TAG = "DeArrow"
        const val MAX_BODY_BYTES = 2L * 1024 * 1024
        const val CACHE_ENTRIES = 256
        const val MAX_CONCURRENT_REQUESTS = 4
        const val HTTP_NOT_FOUND = 404
        const val HTTP_TOO_MANY_REQUESTS = 429
        val HTTP_OK = 200..299
        val CACHE_TTL = 1.hours
    }
}

/** Seconds with `.` and up to 3 decimals, independent of the default locale: 12500 → "12.5", 3000 → "3". */
internal fun formatSeconds(millis: Long): String {
    val whole = millis / MillisPerSecond
    val fraction = (millis % MillisPerSecond).toString().padStart(FractionDigits, '0').trimEnd('0')
    return if (fraction.isEmpty()) whole.toString() else "$whole.$fraction"
}

private const val MillisPerSecond = 1000
private const val FractionDigits = 3
