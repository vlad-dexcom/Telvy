package tv.telvy.data.youtube.newpipe

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.VideoDetails
import kotlin.time.Instant

/**
 * An upcoming premiere/live stream: NewPipe fails its extraction (`LIVE_STREAM_OFFLINE`), so `videoDetails` is built
 * from the player response NewPipe fetched (`videoDetails.isUpcoming`); `streams`/`related` are `Unsupported`.
 */
internal class UpcomingVideoException(val details: VideoDetails, cause: Throwable) :
    Exception("Upcoming video has no streams yet", cause)

internal object UpcomingVideoParser {
    /** [VideoDetails] with `isUpcoming = true` if [body] is the player response of upcoming video [id]. */
    fun parse(body: String, id: VideoId): VideoDetails? = try {
        val root = Json.parseToJsonElement(body) as? JsonObject
        val details = root?.obj("videoDetails")
        if (details == null || details.bool("isUpcoming") != true || details.string("videoId") != id.value) {
            null
        } else {
            build(root, details, id)
        }
    } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") e: RuntimeException) {
        null // not a player response of an upcoming video
    }

    private fun build(root: JsonObject, details: JsonObject, id: VideoId): VideoDetails? {
        val channelId = details.string("channelId")?.let(ChannelId::parseOrNull) ?: return null
        val scheduled = root.obj("playabilityStatus")?.obj("liveStreamability")?.obj("liveStreamabilityRenderer")
            ?.obj("offlineSlate")?.obj("liveStreamOfflineSlateRenderer")?.string("scheduledStartTime")
            ?.toLongOrNull()?.let(Instant::fromEpochSeconds)
        val thumbnails = (details.obj("thumbnail")?.get("thumbnails") as? JsonArray).orEmpty().mapNotNull { item ->
            val thumb = item as? JsonObject ?: return@mapNotNull null
            val url = thumb.string("url")?.let { if (it.startsWith("//")) "https:$it" else it }
            url?.takeIf { it.startsWith("https://") }?.let {
                Thumbnail(it, thumb.int("width")?.coerceAtLeast(0) ?: 0, thumb.int("height")?.coerceAtLeast(0) ?: 0)
            }
        }
        return VideoDetails(
            video = Video(
                id = id,
                title = details.string("title").orEmpty(),
                channel = ChannelRef(channelId, details.string("author").orEmpty()),
                duration = null,
                viewCount = null,
                publishedAt = scheduled,
                thumbnails = thumbnails,
                isLive = false,
            ),
            description = details.string("shortDescription").orEmpty().trim(),
            likeCount = null,
            channel = null,
            tags = (details["keywords"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content },
            category = null,
            chapters = emptyList(),
            isUpcoming = true,
        )
    }

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

    private fun JsonObject.primitive(key: String): JsonPrimitive? = this[key] as? JsonPrimitive

    private fun JsonObject.string(key: String): String? = primitive(key)?.takeIf { it.isString }?.content

    private fun JsonObject.bool(key: String): Boolean? = primitive(key)?.booleanOrNull

    private fun JsonObject.int(key: String): Int? = primitive(key)?.intOrNull

    private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
}
