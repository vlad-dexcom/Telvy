package tv.telvy.data.youtube.innertube

import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.parseQueryString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import tv.telvy.core.common.AppError
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.model.AudioStream
import tv.telvy.core.model.AudioTrackType
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoCodec
import tv.telvy.core.model.VideoId
import tv.telvy.core.model.VideoStream
import tv.telvy.data.youtube.api.CipheredUrl
import tv.telvy.data.youtube.api.VideoDetails
import kotlin.time.Duration.Companion.seconds

/**
 * The age-gated TV `player` response (signed-in-streams §3.2 steps 4–6): playability, the direct formats with their
 * URL parts, and `videoDetails`. Mapping follows the NewPipe mapper's rules (youtube-newpipe §3.4) so the player's
 * track selection behaves the same: adaptive video-only and audio-only formats, MP4/WebM, codecs from `mimeType`,
 * HDR from VP9 profile 2 / 10-bit AV1 or `colorInfo`, ranges, `itag`, `contentLength`, audio tracks. Muxed `formats`
 * (NewPipe maps only video-only streams) and OTF formats are skipped. Never logs anything.
 */
@Suppress("TooManyFunctions", "ReturnCount") // one small function per mapped field group; early returns on absent data
internal object AgeGatedParser {
    /** Status → failure, or null to continue (§3.2 step 4). */
    fun playabilityError(root: JsonObject): AppError? {
        if (TvParser.isBotCheck(root)) return AppError.Unavailable(UnavailableReason.BotCheck, "player: bot check")
        return when (root.obj("playabilityStatus").str("status")) {
            "OK" -> if (root.obj("streamingData") == null) unsupported("player: no streaming data") else null
            "LOGIN_REQUIRED", "AGE_CHECK_REQUIRED", "AGE_VERIFICATION_REQUIRED" ->
                AppError.Unavailable(UnavailableReason.AgeVerificationRequired, "player: age verification required")
            else -> AppError.Unavailable(UnavailableReason.AgeRestricted, "player: not playable")
        }
    }

    /** One kept format: its URL parts (to deobfuscate) and the stream it maps to, with a placeholder URL. */
    class Format(val url: CipheredUrl, val video: VideoStream?, val audio: AudioStream?)

    class Streams(val formats: List<Format>, val hlsUrl: String?, val dashUrl: String?, val expiresIn: Long?)

    /** Kept formats only (`https` on `*.googlevideo.com`, mappable); others are dropped silently (AC-6, AC-11). */
    fun streams(streamingData: JsonObject): Streams {
        val adaptive = streamingData.arr("adaptiveFormats").orEmpty().mapNotNull { it as? JsonObject }
        val audio = adaptive.filter { it.str("mimeType").orEmpty().startsWith("audio/") }
        val hasTrackInfo = audio.any { it.obj("audioTrack") != null }
        val formats = adaptive.mapNotNull { format ->
            if (format.str("type") == OTF) return@mapNotNull null
            val url = cipheredUrl(format) ?: return@mapNotNull null
            val mime = format.str("mimeType").orEmpty()
            when {
                mime.startsWith("video/") -> videoStream(format, mime)?.let { Format(url, it, null) }
                mime.startsWith("audio/") ->
                    audioStream(format, mime, url.url, hasTrackInfo)?.let { Format(url, null, it) }
                else -> null
            }
        }
        return Streams(
            formats = formats,
            hlsUrl = streamingData.str("hlsManifestUrl")?.takeIf(::isStreamHost),
            dashUrl = streamingData.str("dashManifestUrl")?.takeIf(::isStreamHost),
            expiresIn = streamingData.str("expiresInSeconds")?.toLongOrNull()
                ?: streamingData.number("expiresInSeconds")?.toLong(),
        )
    }

    /** Whether `videoDetails` lacks the title, so the details need the `next` response (the TV `player` has none). */
    fun needsMetadata(root: JsonObject): Boolean =
        root.obj("videoDetails")?.let { it.str("videoId") != null && it.str("title") == null } == true

    /** `videoMetadataRenderer` of a TV `next` response (as `videoState` reads it), or null. */
    fun metadata(next: JsonObject): JsonObject? = findFirst(next, "videoMetadataRenderer", setOf("tileRenderer"))

    /**
     * `videoDetails` (+ the `next` [metadata] for what the TV `player` response omits: title, channel name,
     * description) → [VideoDetails]; null if the id is missing or differs from [requested], or there's no title (AC-8).
     */
    fun details(root: JsonObject, requested: VideoId, metadata: JsonObject? = null): VideoDetails? {
        val details = root.obj("videoDetails") ?: return null
        if (details.str("videoId") != requested.value) return null
        if (metadata != null && metadata.str("videoId")?.let { it != requested.value } == true) return null
        val title = details.str("title") ?: metadata.obj("title").text() ?: return null
        val owner = findFirst(metadata, "videoOwnerRenderer")
        val channelId = details.str("channelId")
            ?: owner.obj("navigationEndpoint").obj("browseEndpoint").str("browseId")
        val live = details.bool("isLiveContent") == true && details.bool("isLive") == true
        val video = Video(
            id = requested,
            title = title,
            channel = ChannelRef(
                channelId?.let(ChannelId::parseOrNull),
                details.str("author") ?: owner.obj("title").text().orEmpty(),
            ),
            duration = if (live) null else lengthSeconds(root)?.seconds,
            viewCount = details.str("viewCount")?.toLongOrNull(),
            publishedAt = null,
            thumbnails = thumbnails(details.obj("thumbnail")),
            // isLiveContent stays true after a stream ends; such a video is VOD (NewPipe: POST_LIVE_STREAM).
            isLive = live,
        )
        val tags = (details["keywords"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf(String::isNotBlank) }
        return VideoDetails(
            video = video,
            description = details.str("shortDescription") ?: metadata.obj("description").text().orEmpty(),
            likeCount = null,
            channel = null,
            tags = tags,
            category = null,
            chapters = emptyList(),
            isUpcoming = false,
        )
    }

    fun lengthSeconds(root: JsonObject): Long? =
        root.obj("videoDetails").str("lengthSeconds")?.toLongOrNull()?.takeIf { it > 0 }

    fun isLive(root: JsonObject): Boolean =
        root.obj("videoDetails").let { it.bool("isLiveContent") == true && it.bool("isLive") == true }

    /** `https` on a host ending in `.googlevideo.com` (§3.2 step 5). */
    fun isStreamHost(raw: String): Boolean = try {
        val url = Url(raw)
        val host = url.host.lowercase()
        url.protocol == URLProtocol.HTTPS && raw.startsWith("https://") &&
            host.endsWith(GOOGLEVIDEO) && host.length > GOOGLEVIDEO.length
    } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") e: RuntimeException) {
        false
    }

    private fun cipheredUrl(format: JsonObject): CipheredUrl? {
        val plain = format.str("url")
        val parts = if (plain != null) {
            CipheredUrl(plain, null, null)
        } else {
            val cipher = format.str("signatureCipher") ?: format.str("cipher") ?: return null
            val query = parseQueryString(cipher)
            val url = query["url"] ?: return null
            CipheredUrl(url, query["s"] ?: return null, query["sp"])
        }
        return parts.takeIf { isStreamHost(it.url) }
    }

    private fun videoStream(format: JsonObject, mime: String): VideoStream? {
        val (container, codecs) = mimeParts(mime) ?: return null
        val codecString = codecs.lowercase()
        val codec = videoCodec(codecString) ?: return null
        val itag = format.number("itag")?.toInt()?.takeIf { it > 0 }
        return VideoStream(
            url = PLACEHOLDER,
            codec = codec,
            width = format.number("width")?.toInt()?.coerceAtLeast(0) ?: 0,
            height = format.number("height")?.toInt()?.coerceAtLeast(0) ?: 0,
            fps = format.number("fps")?.toInt()?.coerceAtLeast(0) ?: 0,
            bitrate = format.number("bitrate")?.toLong()?.coerceAtLeast(0) ?: 0,
            isHdr = isHdr(codec, codecString, itag, format),
            mimeType = container,
            itag = itag,
            initRange = range(format.obj("initRange")),
            indexRange = range(format.obj("indexRange")),
            contentLength = contentLength(format),
        )
    }

    private fun audioStream(format: JsonObject, mime: String, url: String, hasTrackInfo: Boolean): AudioStream? {
        val (container, codecs) = mimeParts(mime) ?: return null
        val track = format.obj("audioTrack")
        val type = trackType(url)
        val bitrate = format.number("bitrate")?.toLong()?.takeIf { it > 0 } ?: format.number("averageBitrate")?.toLong()
        return AudioStream(
            url = PLACEHOLDER,
            codecName = codecs,
            bitrate = bitrate?.coerceAtLeast(0) ?: 0,
            language = track.str("id")?.substringBefore('.')?.replace('_', '-')?.takeIf { it.isNotBlank() },
            isDefault = !hasTrackInfo || type == AudioTrackType.Original || track.bool("audioIsDefault") == true,
            mimeType = container,
            trackId = track.str("id"),
            displayName = track.str("displayName"),
            itag = format.number("itag")?.toInt()?.takeIf { it > 0 },
            initRange = range(format.obj("initRange")),
            indexRange = range(format.obj("indexRange")),
            contentLength = contentLength(format),
            trackType = type,
        )
    }

    /** `video/mp4; codecs="avc1.640028"` → (`video/mp4`, `avc1.640028`), only for the containers NewPipe maps. */
    private fun mimeParts(mime: String): Pair<String, String>? {
        val container = mime.substringBefore(';').trim().lowercase()
        if (container !in Containers) return null
        val codecs = mime.substringAfter("codecs=", "").trim().trim('"').substringBefore(',').trim()
        return container to codecs
    }

    private fun videoCodec(codec: String): VideoCodec? = when {
        codec.startsWith("av01") -> VideoCodec.AV1
        codec == "vp9" || codec.startsWith("vp09") -> VideoCodec.VP9
        codec.startsWith("avc1") -> VideoCodec.H264
        else -> null
    }

    private fun isHdr(codec: VideoCodec, codecString: String, itag: Int?, format: JsonObject): Boolean {
        val transfer = format.obj("colorInfo").str("transferCharacteristics")
        if (transfer in HdrTransfers) return true
        return when (codec) {
            VideoCodec.VP9 -> codecString.startsWith("vp09.02.") || (codecString == "vp9" && itag in VP9_HDR_ITAGS)
            VideoCodec.AV1 -> codecString.split('.').getOrNull(AV1_BIT_DEPTH_INDEX) == "10" &&
                (itag in HDR_ITAGS || itag in VP9_HDR_ITAGS)
            VideoCodec.H264 -> false
        }
    }

    /** `xtags=acont=original:lang=en` (URL-encoded in the query) → the track's role, like NewPipe. */
    private fun trackType(url: String): AudioTrackType? {
        val xtags = try {
            Url(url).parameters["xtags"]
        } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") e: RuntimeException) {
            null
        } ?: return null
        val acont = xtags.split(':').firstOrNull { it.startsWith("acont=") }?.substringAfter('=')
        return when (acont) {
            "original" -> AudioTrackType.Original
            "dubbed" -> AudioTrackType.Dubbed
            "descriptive" -> AudioTrackType.Descriptive
            "secondary", "dubbed-auto" -> AudioTrackType.Secondary
            else -> null
        }
    }

    private fun range(obj: JsonObject?): LongRange? {
        val start = obj.str("start")?.toLongOrNull() ?: return null
        val end = obj.str("end")?.toLongOrNull() ?: return null
        return if (start >= 0 && end >= start) start..end else null
    }

    private fun contentLength(format: JsonObject): Long? =
        format.str("contentLength")?.toLongOrNull()?.takeIf { it > 0 }

    /** `//` URLs get `https:`; any other non-https URL is dropped (like the feed tiles). */
    private fun thumbnails(container: JsonObject?): List<Thumbnail> =
        container.arr("thumbnails").orEmpty().mapNotNull { thumb ->
            val raw = thumb.str("url") ?: return@mapNotNull null
            val url = if (raw.startsWith("//")) "https:$raw" else raw
            if (!url.startsWith("https://")) return@mapNotNull null
            Thumbnail(url, thumb.number("width")?.toInt() ?: 0, thumb.number("height")?.toInt() ?: 0)
        }

    private fun unsupported(message: String) = AppError.Unavailable(UnavailableReason.Unsupported, message)

    /** Replaced by the deobfuscated URL before a stream leaves `ageGatedPlayback`. */
    const val PLACEHOLDER = "https://invalid.googlevideo.com/placeholder"
    private const val GOOGLEVIDEO = ".googlevideo.com"
    private const val OTF = "FORMAT_STREAM_TYPE_OTF"
    private const val AV1_BIT_DEPTH_INDEX = 3
    private val VP9_HDR_ITAGS = 330..337
    private val HDR_ITAGS = 694..702
    private val Containers = setOf("video/mp4", "video/webm", "audio/mp4", "audio/webm")
    private val HdrTransfers = setOf(
        "COLOR_TRANSFER_CHARACTERISTICS_SMPTEST2084",
        "COLOR_TRANSFER_CHARACTERISTICS_ARIB_STD_B67",
    )
}
