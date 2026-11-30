package tv.telvy.feature.search.external

import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.ContentItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class GlobalSearchRowsTest {
    private fun video(n: Int, thumbnails: List<Thumbnail> = emptyList(), live: Boolean = false) =
        ContentItem.VideoItem(
            Video(
                id = VideoId("v" + n.toString().padStart(10, '0')),
                title = "Title $n",
                channel = ChannelRef(ChannelId("UC" + "c".repeat(22)), "Channel $n"),
                duration = 2.minutes,
                viewCount = null,
                publishedAt = null,
                thumbnails = thumbnails,
                isLive = live,
            ),
        )

    private val channel =
        ContentItem.ChannelItem(Channel(ChannelId("UC" + "d".repeat(22)), "Ch", emptyList(), null), null, null)

    /** AC-20: videos only, at most MAX_ROWS, allow-listed HTTPS thumbnails, `telvy://video/<id>` intent data. */
    @Test
    fun ac20RowsFromVideosOnly() {
        val items = listOf(channel) + (1..15).map { video(it) }
        val rows = GlobalSearchRows.from(items)
        assertEquals(GlobalSearchRows.MAX_ROWS, rows.size)
        assertEquals((0L until 10L).toList(), rows.map { it.id })
        val first = rows.first()
        assertEquals("Title 1", first.title)
        assertEquals("Channel 1", first.channel)
        assertEquals(120_000L, first.durationMs)
        assertEquals("telvy://video/v0000000001", first.intentData)
        assertEquals(5.seconds, GlobalSearchRows.Timeout)
    }

    @Test
    fun ac20ThumbnailOnlyFromAllowedHosts() {
        val allowed = Thumbnail("https://i.ytimg.com/vi/x/hq.jpg", 480, 360)
        val small = Thumbnail("https://i.ytimg.com/vi/x/default.jpg", 120, 90)
        val foreign = Thumbnail("https://evil.example.com/big.jpg", 1920, 1080)
        val cleartext = Thumbnail("http://i.ytimg.com/vi/x/hq.jpg", 1280, 720)
        val best = GlobalSearchRows.from(listOf(video(1, listOf(small, allowed, foreign)))).single()
        assertEquals(allowed.url, best.thumbnailUrl)
        assertNull(GlobalSearchRows.from(listOf(video(1, listOf(foreign, cleartext)))).single().thumbnailUrl)
        assertNull(GlobalSearchRows.from(listOf(video(1))).single().thumbnailUrl)
    }

    @Test
    fun ac20LiveRowHasNoDuration() {
        val row = GlobalSearchRows.from(listOf(video(1, live = true))).single()
        assertEquals(true, row.isLive)
        assertNull(row.durationMs)
    }
}
