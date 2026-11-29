package tv.telvy.data.youtube.newpipe

import tv.telvy.core.model.StreamInfo
import tv.telvy.core.model.VideoId
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant
import org.schabi.newpipe.extractor.stream.StreamInfo as NpStreamInfo

/** One NewPipe extraction of a video, shared by `videoDetails`, `streams` and `related`. */
internal class Extraction(
    val info: NpStreamInfo,
    val fetchedAt: Instant,
    /** `null` when the video has no playable stream (the mapping failure is kept in [streamsError]). */
    val streams: StreamInfo?,
    val streamsError: Exception?,
) {
    val carriesPot: Boolean = streams?.let(StreamMapper::carriesPot) ?: false
}

/**
 * In-memory LRU of [Extraction]s (§3.4 Cache): at most [maxSize] entries, each served for [ttl] unless its stream
 * URLs expire within [ttl]. Also remembers, per video, whether the last extraction's URLs carried a `pot`.
 */
internal class StreamInfoCache(private val clock: Clock, private val ttl: Duration, private val maxSize: Int) {
    private val entries = LinkedHashMap<String, Extraction>(INITIAL_CAPACITY, LOAD_FACTOR, true)
    private val potCarriers = LinkedHashMap<String, Boolean>(INITIAL_CAPACITY, LOAD_FACTOR, true)

    @Synchronized
    fun get(id: VideoId): Extraction? {
        val entry = entries[id.value] ?: return null
        val now = clock.now()
        val expiresAt = entry.streams?.expiresAt
        val stale = now - entry.fetchedAt >= ttl || (expiresAt != null && expiresAt - now <= ttl)
        if (stale) entries.remove(id.value)
        return entry.takeUnless { stale }
    }

    @Synchronized
    fun put(id: VideoId, extraction: Extraction) {
        entries[id.value] = extraction
        potCarriers[id.value] = extraction.carriesPot
        trim(entries)
        trim(potCarriers)
    }

    /** Evicts [id]; returns whether its last extraction carried a `pot` (and forgets that too). */
    @Synchronized
    fun evict(id: VideoId): Boolean {
        entries.remove(id.value)
        return potCarriers.remove(id.value) ?: false
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    val size: Int
        @Synchronized get() = entries.size

    private fun trim(map: LinkedHashMap<String, *>) {
        while (map.size > maxSize) map.remove(map.keys.first())
    }

    private companion object {
        const val INITIAL_CAPACITY = 16
        const val LOAD_FACTOR = 0.75f
    }
}
