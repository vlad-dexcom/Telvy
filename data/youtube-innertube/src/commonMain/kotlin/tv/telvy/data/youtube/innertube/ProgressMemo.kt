package tv.telvy.data.youtube.innertube

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.WatchProgress

/**
 * The account's watch progress last seen on feed tiles, per account and video, in memory only (innertube §8). The TV
 * `next` response carries no resume overlay for the requested video itself, so `videoState` falls back to this. Tiles
 * without progress change nothing (not every shelf draws the overlay); the oldest entries are dropped beyond
 * [capacity]. Entries of an account are dropped when it is signed out or removed ([retainAccounts]); [isListed] is
 * checked under the same lock, so a feed answered for an account that was just signed out is not remembered.
 */
internal class ProgressMemo(
    private val isListed: (accountId: String) -> Boolean = { true },
    private val capacity: Int = DEFAULT_CAPACITY,
) {
    private val mutex = Mutex()
    private val entries = LinkedHashMap<Pair<String, VideoId>, WatchProgress>()

    suspend fun remember(accountId: String, items: List<Any?>) {
        val videos = items.mapNotNull { entry ->
            val feed = entry as? FeedEntry
            val video = (feed?.item as? ContentItem.VideoItem)?.video?.id
            val progress = feed?.progress
            if (video != null && progress != null) video to progress else null
        }
        if (videos.isEmpty()) return
        mutex.withLock {
            if (!isListed(accountId)) return
            for ((video, progress) in videos) {
                val key = accountId to video
                entries.remove(key)
                entries[key] = progress
            }
            while (entries.size > capacity) entries.remove(entries.keys.first())
        }
    }

    /** Drops the entries of every account not in [accountIds] (library §3.3: nothing outlives a sign-out). */
    suspend fun retainAccounts(accountIds: Set<String>) {
        mutex.withLock { entries.keys.removeAll { it.first !in accountIds } }
    }

    /** Forgets the progress of [video] for [accountId] (after it was removed from the account's history). */
    suspend fun forget(accountId: String, video: VideoId) {
        mutex.withLock { entries.remove(accountId to video) }
    }

    suspend fun get(accountId: String, video: VideoId): WatchProgress? = mutex.withLock { entries[accountId to video] }

    private companion object {
        const val DEFAULT_CAPACITY = 1_000
    }
}
