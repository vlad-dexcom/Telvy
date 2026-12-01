package tv.telvy.feature.search.external

import tv.telvy.core.model.YouTubeImagePolicy
import tv.telvy.data.youtube.api.ContentItem
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Rows for the Android TV system search UI (voice-search §3.5): public data only, no account, no stream URL. */
public object GlobalSearchRows {
    public const val MAX_ROWS: Int = 10

    /** Per provider query; afterwards the provider returns an empty cursor. */
    public val Timeout: Duration = 5.seconds

    public data class Row(
        val id: Long,
        val title: String,
        val channel: String?,
        val thumbnailUrl: String?,
        val durationMs: Long?,
        val isLive: Boolean,
        /** `telvy://video/<id>`, opened by `ExternalSearchActivity` as `ACTION_VIEW`. */
        val intentData: String,
    )

    /** Videos only, first [MAX_ROWS]; the largest thumbnail that [YouTubeImagePolicy] allows, else none. */
    public fun from(items: List<ContentItem>): List<Row> =
        items.filterIsInstance<ContentItem.VideoItem>().take(MAX_ROWS).mapIndexed { index, item ->
            val video = item.video
            Row(
                id = index.toLong(),
                title = video.title,
                channel = video.channel.name.ifBlank { null },
                thumbnailUrl = video.thumbnails.filter { YouTubeImagePolicy.isAllowed(it.url) }
                    .maxByOrNull { it.width }?.url,
                durationMs = video.duration?.inWholeMilliseconds?.takeIf { !video.isLive },
                isLive = video.isLive,
                intentData = ExternalSearchParser.VIDEO_URI_PREFIX + video.id.value,
            )
        }
}
