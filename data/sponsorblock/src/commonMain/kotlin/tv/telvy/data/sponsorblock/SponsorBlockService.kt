package tv.telvy.data.sponsorblock

import io.ktor.client.HttpClient
import io.ktor.client.plugins.retry
import io.ktor.client.request.parameter
import io.ktor.http.HttpMethod
import io.ktor.http.URLProtocol
import io.ktor.http.path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.model.Segment
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.model.VideoId
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.Settings
import tv.telvy.data.thirdparty.api.SponsorBlockCategories
import tv.telvy.data.thirdparty.api.SponsorBlockSegments
import tv.telvy.data.thirdparty.api.VideoIdHash
import tv.telvy.player.api.SegmentAction
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds

/**
 * SponsorBlock segments by SHA-256 hash prefix (spec §3.3). [httpClient] is invoked lazily on the first enabled
 * request, on [DispatcherProvider.io]; it must return the client of [createSponsorBlockHttpClient]. Turning
 * SponsorBlock off clears the cache. The opt-in "viewed" ping runs on [scope].
 */
public class SponsorBlockService(
    httpClient: () -> HttpClient,
    private val settings: Settings,
    private val categories: SponsorBlockCategories,
    private val dispatchers: DispatcherProvider,
    clock: Clock,
    private val scope: CoroutineScope,
) : SponsorBlockSegments {
    private val client by lazy(httpClient)
    private val cache = MemoryCache<BucketKey, Map<String, List<FetchedSegment>>>(CACHE_TTL, CACHE_ENTRIES, clock)
    private val rateLimit = RateLimit(clock)
    private val playbackMutex = Mutex()

    /** Fetched segments and already pinged UUIDs of the latest [segments] call per video (most recent last). */
    private val playbacks = LinkedHashMap<VideoId, Playback>()

    init {
        scope.launch {
            settings.observe(AppSettings.SponsorBlockEnabled).collect { enabled ->
                if (!enabled) {
                    cache.clear()
                    playbackMutex.withLock { playbacks.clear() }
                }
            }
        }
    }

    @Suppress("ReturnCount", "TooGenericExceptionCaught")
    override suspend fun segments(videoId: VideoId): List<Segment> {
        if (!settings.get(AppSettings.SponsorBlockEnabled)) return emptyList()
        val actions = categories.actions.value
        val requested = SegmentCategory.entries
            .filter { (actions[it] ?: SegmentAction.Off) != SegmentAction.Off }
            .map { it.apiName }
            .sorted()
        if (requested.isEmpty() || rateLimit.isLimited()) return emptyList()
        val prefix = VideoIdHash.prefix(videoId)
        val bucket = try {
            cache.get(BucketKey(prefix, requested)) { fetch(prefix, requested) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG) { "SponsorBlock lookup failed: ${e::class.simpleName}" }
            throw e
        }
        val fetched = bucket[videoId.value].orEmpty().filter { it.segment.category.apiName in requested }
        playbackMutex.withLock {
            playbacks.remove(videoId)
            playbacks[videoId] = Playback(fetched)
            while (playbacks.size > MAX_PLAYBACKS) playbacks.remove(playbacks.keys.first())
        }
        return fetched.map { it.segment }
    }

    @Suppress("TooGenericExceptionCaught") // never throws (spec §3.1)
    override fun reportSkipped(videoId: VideoId, segment: Segment) {
        scope.launch(dispatchers.io) {
            try {
                val enabled = settings.get(AppSettings.SponsorBlockEnabled)
                if (enabled && settings.get(AppSettings.SponsorBlockSendViews)) {
                    claimUuids(videoId, segment).forEach { ping(it) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG) { "SponsorBlock viewed ping failed: ${e::class.simpleName}" }
            }
        }
    }

    /** UUIDs inside [segment] ± 0.5 s whose category is Skip or Ask, each returned once per [segments] call. */
    private suspend fun claimUuids(videoId: VideoId, segment: Segment): List<String> {
        val actions = categories.actions.value
        return playbackMutex.withLock {
            val playback = playbacks[videoId] ?: return@withLock emptyList()
            playback.fetched
                .filter { fetched ->
                    val s = fetched.segment
                    val action = actions[s.category]
                    (action == SegmentAction.Skip || action == SegmentAction.Ask) &&
                        s.start >= segment.start - PING_TOLERANCE && s.end <= segment.end + PING_TOLERANCE
                }
                .map { it.uuid }
                .filter { playback.pinged.add(it) }
        }
    }

    @Suppress("TooGenericExceptionCaught") // a failed ping is only logged (spec §3.3.3)
    private suspend fun ping(uuid: String) {
        if (rateLimit.isLimited()) return
        try {
            val reply = client.exchange(maxBytes = 0) {
                method = HttpMethod.Post
                url {
                    protocol = URLProtocol.HTTPS
                    host = SPONSORBLOCK_HOST
                    path("api", "viewedVideoSponsorTime")
                }
                parameter("UUID", uuid)
                retry { noRetry() }
            }
            if (reply.status == HTTP_TOO_MANY_REQUESTS) rateLimit.onTooManyRequests(reply.retryAfter)
            if (reply.status !in HTTP_OK) Log.w(TAG) { "SponsorBlock viewed ping failed: HTTP ${reply.status}" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG) { "SponsorBlock viewed ping failed: ${e::class.simpleName}" }
        }
    }

    private suspend fun fetch(
        prefix: String,
        requested: List<String>,
    ): MemoryCache.Loaded<Map<String, List<FetchedSegment>>> = withContext(dispatchers.io) {
        val reply = client.exchange(MAX_BODY_BYTES) {
            method = HttpMethod.Get
            url {
                protocol = URLProtocol.HTTPS
                host = SPONSORBLOCK_HOST
                path("api", "skipSegments", prefix)
            }
            parameter("categories", requested.joinToString(",", "[", "]") { "\"$it\"" })
            parameter("actionTypes", "[\"skip\"]")
        }
        when (reply.status) {
            in HTTP_OK -> MemoryCache.Loaded(parseSegmentBucket(checkNotNull(reply.body)), cache = true)
            HTTP_NOT_FOUND -> MemoryCache.Loaded(emptyMap(), cache = true)
            HTTP_TOO_MANY_REQUESTS -> {
                rateLimit.onTooManyRequests(reply.retryAfter)
                Log.w(TAG) { "SponsorBlock rate limited" }
                MemoryCache.Loaded(emptyMap(), cache = false)
            }
            else -> throw SponsorBlockStatusException(reply.status)
        }
    }

    private data class BucketKey(val prefix: String, val categories: List<String>)

    private class Playback(val fetched: List<FetchedSegment>) {
        val pinged = mutableSetOf<String>()
    }

    private companion object {
        const val TAG = "SponsorBlock"
        const val MAX_BODY_BYTES = 2L * 1024 * 1024
        const val CACHE_ENTRIES = 64
        const val MAX_PLAYBACKS = 16
        const val HTTP_NOT_FOUND = 404
        const val HTTP_TOO_MANY_REQUESTS = 429
        val HTTP_OK = 200..299
        val CACHE_TTL = 1.hours
        val PING_TOLERANCE = 500.milliseconds
    }
}

/** Unexpected HTTP status of a lookup; the message holds only the status code. */
internal class SponsorBlockStatusException(status: Int) : IllegalStateException("HTTP $status")
