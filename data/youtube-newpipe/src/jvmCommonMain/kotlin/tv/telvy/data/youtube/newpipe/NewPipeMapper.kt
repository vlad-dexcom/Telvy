package tv.telvy.data.youtube.newpipe

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.localization.DateWrapper
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeChannelLinkHandlerFactory
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubePlaylistLinkHandlerFactory
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeStreamLinkHandlerFactory
import org.schabi.newpipe.extractor.stream.Description
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import tv.telvy.core.common.Log
import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.ContentItem
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** NewPipe list items, images, IDs and counts → `core:model` / `youtube-api` models (§3.4 Mapping). */
@Suppress("TooManyFunctions") // one small function per mapped type/field
internal object NewPipeMapper {
    private const val TAG = "YouTube"

    fun contentItems(items: List<InfoItem>): List<ContentItem> = items.mapNotNull(::contentItem)

    fun contentItem(item: InfoItem): ContentItem? = when (item) {
        is StreamInfoItem -> video(item)?.let(ContentItem::VideoItem)
        is ChannelInfoItem -> channelItem(item)
        is PlaylistInfoItem -> playlist(item)?.let(ContentItem::PlaylistItem)
        else -> null
    } ?: run {
        Log.d(TAG) { "Dropped ${item.infoType} item without a valid ID" }
        null
    }

    fun videos(items: List<StreamInfoItem>): List<Video> = items.mapNotNull { item ->
        video(item) ?: run {
            Log.d(TAG) { "Dropped ${item.infoType} item without a valid ID" }
            null
        }
    }

    private fun video(item: StreamInfoItem): Video? {
        val id = videoId(item.url)
        val channelId = channelId(item.uploaderUrl)
        if (id == null || channelId == null) return null
        val live = item.streamType.isLive()
        return Video(
            id = id,
            title = item.name.orEmpty(),
            channel = ChannelRef(channelId, item.uploaderName.orEmpty()),
            duration = if (live) null else durationOrNull(item.duration),
            viewCount = countOrNull(item.viewCount),
            publishedAt = instantOrNull(item.uploadDate),
            thumbnails = thumbnails(item.thumbnails),
            isLive = live,
        )
    }

    private fun channelItem(item: ChannelInfoItem): ContentItem.ChannelItem? {
        val id = channelId(item.url) ?: return null
        return ContentItem.ChannelItem(
            channel = Channel(id, item.name.orEmpty(), thumbnails(item.thumbnails), countOrNull(item.subscriberCount)),
            description = item.description?.takeIf { it.isNotBlank() },
            videoCount = countOrNull(item.streamCount),
        )
    }

    private fun playlist(item: PlaylistInfoItem): Playlist? {
        val id = playlistId(item.url) ?: return null
        val ownerId = channelId(item.uploaderUrl)
        return Playlist(
            id = id,
            title = item.name.orEmpty(),
            owner = ownerId?.let { ChannelRef(it, item.uploaderName.orEmpty()) },
            videoCount = countOrNull(item.streamCount)?.toIntOrNullSafe(),
            thumbnails = thumbnails(item.thumbnails),
        )
    }

    fun videoId(url: String?): VideoId? = idOrNull(url) { YoutubeStreamLinkHandlerFactory.getInstance().getId(it) }
        ?.let(VideoId::parseOrNull)

    fun channelId(url: String?): ChannelId? = idOrNull(url) { YoutubeChannelLinkHandlerFactory.getInstance().getId(it) }
        ?.removePrefix("channel/")
        ?.let(ChannelId::parseOrNull)

    fun playlistId(url: String?): PlaylistId? =
        idOrNull(url) { YoutubePlaylistLinkHandlerFactory.getInstance().getId(it) }?.let(PlaylistId::parseOrNull)

    private inline fun idOrNull(url: String?, extract: (String) -> String): String? {
        if (url.isNullOrBlank()) return null
        return try {
            extract(url)
        } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") e: Exception) {
            null
        }
    }

    /** `//` → `https:`; other non-https URLs are dropped; unknown width/height → 0. */
    fun thumbnails(images: List<Image>?): List<Thumbnail> = images.orEmpty().mapNotNull { image ->
        val url = image.url.let { if (it.startsWith("//")) "https:$it" else it }
        if (!url.startsWith("https://")) {
            null
        } else {
            Thumbnail(url, image.width.coerceAtLeast(0), image.height.coerceAtLeast(0))
        }
    }

    /** NewPipe reports unknown counts as `-1` (or other negatives). */
    fun countOrNull(value: Long): Long? = value.takeIf { it >= 0 }

    fun durationOrNull(seconds: Long): Duration? = seconds.takeIf { it > 0 }?.seconds

    fun instantOrNull(date: DateWrapper?): Instant? =
        date?.instant?.let { Instant.fromEpochSeconds(it.epochSecond, it.nano) }

    fun StreamType.isLive(): Boolean = this == StreamType.LIVE_STREAM || this == StreamType.AUDIO_LIVE_STREAM

    private fun Long.toIntOrNullSafe(): Int? = takeIf { it <= Int.MAX_VALUE }?.toInt()

    /** NewPipe description → plain text: HTML markup removed, `<br>` → newline, URL links shown as their target. */
    fun plainText(description: Description?): String {
        if (description == null) return ""
        return when (description.type) {
            Description.Type.HTML -> htmlToText(description.content)
            Description.Type.MARKDOWN -> markdownToText(description.content)
            else -> description.content
        }.trim()
    }

    private fun htmlToText(html: String): String {
        val builder = StringBuilder()
        appendText(Jsoup.parseBodyFragment(html).body(), builder)
        return builder.toString()
    }

    private fun appendText(node: Node, out: StringBuilder) {
        when (node) {
            is TextNode -> out.append(node.wholeText)
            is Element -> when (node.tagName().lowercase()) {
                "br" -> out.append('\n')
                "a" -> out.append(linkText(node))
                else -> {
                    node.childNodes().forEach { appendText(it, out) }
                    if (node.isBlock && node.tagName() != "body") out.append('\n')
                }
            }
        }
    }

    // Links whose visible text is a (possibly truncated) URL are shown as their full target; others as their text.
    private fun linkText(anchor: Element): String {
        val text = anchor.text()
        val href = anchor.attr("href")
        val looksLikeUrl = text.startsWith("http://") || text.startsWith("https://") || text.startsWith("www.") ||
            text.endsWith("...") || text.endsWith("…")
        return if (looksLikeUrl && href.startsWith("https://")) href else text
    }

    private val MARKDOWN_LINK = Regex("""\[([^\]]*)]\(([^)\s]+)\)""")
    private val MARKDOWN_EMPHASIS = Regex("""(\*\*|__|\*|_|~~|`)""")

    private fun markdownToText(markdown: String): String =
        MARKDOWN_EMPHASIS.replace(MARKDOWN_LINK.replace(markdown) { "${it.groupValues[1]} (${it.groupValues[2]})" }, "")
}
