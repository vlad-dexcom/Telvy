package tv.telvy.feature.library

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.database.TelvyDatabase
import tv.telvy.core.database.Watch_history
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.security.Crypto
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.WatchProgress
import kotlin.jvm.JvmInline
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/** Opaque identity key of local rows (library §3.3). The raw account ID is never stored. */
@JvmInline
public value class HistoryOwner internal constructor(public val key: String) {
    override fun toString(): String = if (this == Guest) "HistoryOwner(guest)" else "HistoryOwner(account)"

    public companion object {
        private const val OWNER_HASH_CHARS = 16

        public val Guest: HistoryOwner = HistoryOwner("guest")

        /** `"acct:"` + the first 16 lowercase hex characters of SHA-256(`"wh:"` + [accountId]). */
        public fun account(accountId: String): HistoryOwner {
            val hash = Crypto.sha256("wh:$accountId".encodeToByteArray())
            return HistoryOwner("acct:" + hash.toHex().take(OWNER_HASH_CHARS))
        }
    }
}

public data class LocalWatchEntry(
    val video: VideoId,
    val title: String,
    val channel: ChannelRef,
    val position: Duration,
    val duration: Duration?,
    val updatedAt: Instant,
) {
    /** Duration known and position ≥ duration. */
    public val isCompleted: Boolean get() = duration != null && position >= duration

    /** Titles and IDs are user data (plan §3.8). */
    override fun toString(): String = "LocalWatchEntry(position=$position, duration=$duration, updatedAt=$updatedAt)"
}

public interface LocalWatchHistory {
    /** Newest first, at most [limit]; rows with an invalid stored ID are skipped. */
    public fun observe(owner: HistoryOwner, limit: Int = 200): Flow<List<LocalWatchEntry>>

    public suspend fun get(owner: HistoryOwner, video: VideoId): LocalWatchEntry?

    /** Upserts with Clock.now() and trims the owner to [MAX_ENTRIES_PER_OWNER]. */
    public suspend fun put(owner: HistoryOwner, entry: LocalWatchEntry)

    public suspend fun clear(owner: HistoryOwner)

    /** Deletes the row of [video] for [owner], if any; other owners' rows are untouched (continue-watching §3.3). */
    public suspend fun remove(owner: HistoryOwner, video: VideoId)

    /** Deletes the rows of every owner except Guest and [owners]. */
    public suspend fun retainAccounts(owners: Set<HistoryOwner>)

    public companion object {
        public const val MAX_ENTRIES_PER_OWNER: Int = 500
    }
}

/** SQLDelight implementation; all I/O on DispatcherProvider.io. */
public class DatabaseLocalWatchHistory(
    db: TelvyDatabase,
    private val clock: Clock,
    private val dispatchers: DispatcherProvider,
) : LocalWatchHistory {
    private val queries = db.watchHistoryQueries

    override fun observe(owner: HistoryOwner, limit: Int): Flow<List<LocalWatchEntry>> =
        queries.selectRecent(owner.key, limit.toLong()).asFlow().mapToList(dispatchers.io)
            .map { rows -> rows.mapNotNull { it.toEntry() } }

    override suspend fun get(owner: HistoryOwner, video: VideoId): LocalWatchEntry? = withContext(dispatchers.io) {
        queries.selectOne(owner.key, video.value).executeAsOneOrNull()?.toEntry()
    }

    override suspend fun put(owner: HistoryOwner, entry: LocalWatchEntry): Unit = withContext(dispatchers.io) {
        queries.transaction {
            queries.upsert(
                owner = owner.key,
                video_id = entry.video.value,
                title = entry.title,
                channel_id = entry.channel.id?.value.orEmpty(),
                channel_name = entry.channel.name,
                position_ms = entry.position.inWholeMilliseconds.coerceAtLeast(0),
                duration_ms = entry.duration?.inWholeMilliseconds?.coerceAtLeast(0) ?: 0,
                updated_at_ms = clock.now().toEpochMilliseconds(),
            )
            queries.trimOwner(owner.key, LocalWatchHistory.MAX_ENTRIES_PER_OWNER.toLong())
        }
    }

    override suspend fun clear(owner: HistoryOwner): Unit = withContext(dispatchers.io) {
        queries.deleteOwner(owner.key)
    }

    override suspend fun remove(owner: HistoryOwner, video: VideoId): Unit = withContext(dispatchers.io) {
        queries.deleteOne(owner.key, video.value)
    }

    override suspend fun retainAccounts(owners: Set<HistoryOwner>): Unit = withContext(dispatchers.io) {
        queries.deleteOwnersExcept((owners + HistoryOwner.Guest).map { it.key })
    }

    override fun toString(): String = "DatabaseLocalWatchHistory"
}

private fun Watch_history.toEntry(): LocalWatchEntry? {
    val video = VideoId.parseOrNull(video_id)
    // An empty channel_id is a channel without ID (ChannelRef.id == null); anything else must be valid.
    val channel = ChannelId.parseOrNull(channel_id)
    if (video == null || (channel == null && channel_id.isNotEmpty())) return null
    return LocalWatchEntry(
        video = video,
        title = title,
        channel = ChannelRef(channel, channel_name),
        position = position_ms.milliseconds,
        duration = duration_ms.takeIf { it > 0 }?.milliseconds,
        updatedAt = Instant.fromEpochMilliseconds(updated_at_ms),
    )
}

/** Guest History item (library §3.3): thumbnails derived from the validated ID only. */
internal fun LocalWatchEntry.toFeedEntry(): FeedEntry = FeedEntry(
    item = ContentItem.VideoItem(
        Video(
            id = video,
            title = title,
            channel = channel,
            duration = duration,
            viewCount = null,
            publishedAt = null,
            thumbnails = derivedThumbnails(video),
            isLive = false,
        ),
    ),
    progress = duration?.let { total -> WatchProgress((position / total).toFloat().coerceIn(0f, 1f), position) },
)

@Suppress("MagicNumber") // Fixed sizes of YouTube's mqdefault/hqdefault thumbnails.
internal fun derivedThumbnails(video: VideoId): List<Thumbnail> = listOf(
    Thumbnail("https://i.ytimg.com/vi/${video.value}/mqdefault.jpg", 320, 180),
    Thumbnail("https://i.ytimg.com/vi/${video.value}/hqdefault.jpg", 480, 360),
)

@Suppress("MagicNumber")
private fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
