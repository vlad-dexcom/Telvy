package tv.telvy.data.youtube.newpipe

import io.ktor.http.Url
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Frameset
import org.schabi.newpipe.extractor.stream.Stream
import tv.telvy.core.common.Log
import tv.telvy.core.model.AudioStream
import tv.telvy.core.model.AudioTrackType
import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Storyboard
import tv.telvy.core.model.StoryboardLevel
import tv.telvy.core.model.StreamInfo
import tv.telvy.core.model.SubtitleTrack
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoCodec
import tv.telvy.core.model.VideoId
import tv.telvy.core.model.VideoStream
import tv.telvy.core.model.YouTubeImagePolicy
import tv.telvy.data.youtube.api.Chapter
import tv.telvy.data.youtube.api.VideoDetails
import tv.telvy.data.youtube.newpipe.NewPipeMapper.isLive
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import org.schabi.newpipe.extractor.stream.AudioStream as NpAudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType as NpAudioTrackType
import org.schabi.newpipe.extractor.stream.StreamInfo as NpStreamInfo
import org.schabi.newpipe.extractor.stream.SubtitlesStream as NpSubtitlesStream
import org.schabi.newpipe.extractor.stream.VideoStream as NpVideoStream

/** NewPipe `StreamInfo` → [VideoDetails] and [StreamInfo] (§3.4 Mapping, M1–M6, requestHeaders). */
@Suppress("TooManyFunctions") // one small function per mapped field group
internal object StreamMapper {
    private const val TAG = "YouTube"
    private const val SCRIPT_LENGTH = 4
    private const val AV1_BIT_DEPTH_INDEX = 3
    private const val TIMED_TEXT_PREFIX = "https://www.youtube.com/api/timedtext"
    private const val YOUTUBE_ORIGIN = "https://www.youtube.com"
    private val VP9_HDR_ITAGS = 330..337
    private val HDR_ITAGS = 694..702

    fun videoDetails(info: NpStreamInfo, isUpcoming: Boolean = false): VideoDetails {
        val id = VideoId.parseOrNull(info.id.orEmpty()) ?: throw ParsingException("Invalid video ID")
        val channelId = NewPipeMapper.channelId(info.uploaderUrl) ?: throw ParsingException("Invalid channel ID")
        val live = info.streamType.isLive()
        val video = Video(
            id = id,
            title = info.name.orEmpty(),
            channel = ChannelRef(channelId, info.uploaderName.orEmpty()),
            duration = if (live) null else NewPipeMapper.durationOrNull(info.duration),
            viewCount = NewPipeMapper.countOrNull(info.viewCount),
            publishedAt = NewPipeMapper.instantOrNull(info.uploadDate),
            thumbnails = NewPipeMapper.thumbnails(info.thumbnails),
            isLive = live,
        )
        return VideoDetails(
            video = video,
            description = NewPipeMapper.plainText(info.description),
            likeCount = NewPipeMapper.countOrNull(info.likeCount),
            channel = Channel(
                id = channelId,
                name = info.uploaderName.orEmpty(),
                avatar = NewPipeMapper.thumbnails(info.uploaderAvatars),
                subscriberCount = NewPipeMapper.countOrNull(info.uploaderSubscriberCount),
            ),
            tags = info.tags.orEmpty().filter { it.isNotBlank() },
            category = info.category?.takeIf { it.isNotBlank() },
            chapters = info.streamSegments.orEmpty().map { Chapter(it.startTimeSeconds.seconds, it.title.orEmpty()) },
            isUpcoming = isUpcoming,
        )
    }

    /**
     * [poTokenExpiry] is the `expiresAt` of the PoToken NewPipe used for this extraction, if any (M3).
     * Throws [NoPlayableStreamsException] if nothing playable remains.
     */
    fun streamInfo(info: NpStreamInfo, visionOsUserAgent: String, poTokenExpiry: Instant?): StreamInfo {
        val id = VideoId.parseOrNull(info.id.orEmpty()) ?: throw ParsingException("Invalid video ID")
        val video = info.videoOnlyStreams.orEmpty().filter(::isProgressiveUrl).mapNotNull(::videoStream)
        val audioSources = info.audioStreams.orEmpty().filter(::isProgressiveUrl)
        val audio = audioStreams(audioSources)
        val hls = info.hlsUrl?.takeIf { it.startsWith("https://") }
        val dash = info.dashMpdUrl?.takeIf { it.startsWith("https://") }
        val hasManifest = hls != null || dash != null
        if (video.isEmpty() && audio.isEmpty() && !hasManifest) throw NoPlayableStreamsException()
        val urls = video.map { it.url } + audio.map { it.url } + listOfNotNull(hls, dash)
        val live = info.streamType.isLive()
        return StreamInfo(
            videoId = id,
            video = video,
            audio = audio,
            subtitles = info.subtitles.orEmpty().mapNotNull(::subtitle),
            hlsUrl = hls,
            dashUrl = dash,
            expiresAt = listOfNotNull(minExpire(urls), poTokenExpiry).minOrNull(),
            requestHeaders = requestHeaders(urls, visionOsUserAgent),
            isLive = live,
            duration = if (live) null else NewPipeMapper.durationOrNull(info.duration),
            storyboard = if (live) null else storyboard(info.previewFrames.orEmpty()),
        )
    }

    /**
     * Storyboard levels (progressive-seek §3.9). NewPipe has already filled in the URL template (`$L`, `$N`,
     * `$M`, `sigh`), so every final sprite URL is checked: a level with an URL that is not HTTPS or not allowed by
     * [YouTubeImagePolicy], or with an invalid grid, is dropped. Only counts are logged.
     */
    fun storyboard(framesets: List<Frameset>): Storyboard? {
        val levels = framesets.mapNotNull(::storyboardLevel).sortedBy { it.frameWidth }
        if (levels.size < framesets.size) Log.d(TAG) { "Dropped ${framesets.size - levels.size} storyboard level(s)" }
        return levels.takeIf { it.isNotEmpty() }?.let(::Storyboard)
    }

    private fun storyboardLevel(set: Frameset): StoryboardLevel? {
        val urls = set.urls.orEmpty()
        if (urls.isEmpty() || !urls.all(YouTubeImagePolicy::isAllowed)) return null
        return try {
            StoryboardLevel(
                urls = urls,
                frameWidth = set.frameWidth,
                frameHeight = set.frameHeight,
                columns = set.framesPerPageX,
                rows = set.framesPerPageY,
                frameCount = set.totalCount,
                frameDuration = set.durationPerFrame.milliseconds,
            )
        } catch (@Suppress("SwallowedException") e: IllegalArgumentException) {
            null
        }
    }

    /** Whether any returned stream URL carries a PoToken (`pot=`). */
    fun carriesPot(info: StreamInfo): Boolean =
        (info.video.map { it.url } + info.audio.map { it.url } + listOfNotNull(info.hlsUrl, info.dashUrl))
            .any { url -> queryParameter(url, "pot") != null || url.contains("/pot/") }

    private fun isProgressiveUrl(stream: Stream): Boolean =
        stream.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && stream.isUrl &&
            stream.content.startsWith("https://")

    private fun videoStream(stream: NpVideoStream): VideoStream? {
        val codecString = stream.codec.orEmpty().lowercase()
        val codec = videoCodec(codecString)
        val mimeType = codec?.let { mimeType(stream) }
        if (codec == null || mimeType == null) return null
        val itag = stream.itag.takeIf { it > 0 }
        return VideoStream(
            url = stream.content,
            codec = codec,
            width = stream.width.coerceAtLeast(0),
            height = stream.height.coerceAtLeast(0),
            fps = stream.fps.coerceAtLeast(0),
            bitrate = stream.bitrate.coerceAtLeast(0).toLong(),
            isHdr = isHdr(codec, codecString, itag),
            mimeType = mimeType,
            itag = itag,
            initRange = range(stream.initStart, stream.initEnd),
            indexRange = range(stream.indexStart, stream.indexEnd),
            contentLength = stream.itagItem?.contentLength?.takeIf { it > 0 },
        )
    }

    private fun audioStreams(streams: List<NpAudioStream>): List<AudioStream> {
        val hasTrackInfo = streams.any { it.audioTrackId != null || it.audioTrackType != null }
        return streams.mapNotNull { stream ->
            val mimeType = mimeType(stream) ?: return@mapNotNull null
            AudioStream(
                url = stream.content,
                codecName = stream.codec.orEmpty(),
                bitrate = (stream.bitrate.takeIf { it > 0 } ?: stream.averageBitrate).coerceAtLeast(0).toLong(),
                language = stream.audioLocale?.let(::languageTag),
                isDefault = !hasTrackInfo || stream.audioTrackType == NpAudioTrackType.ORIGINAL,
                mimeType = mimeType,
                trackId = stream.audioTrackId,
                displayName = stream.audioTrackName,
                itag = stream.itag.takeIf { it > 0 },
                initRange = range(stream.initStart, stream.initEnd),
                indexRange = range(stream.indexStart, stream.indexEnd),
                contentLength = stream.itagItem?.contentLength?.takeIf { it > 0 },
                trackType = trackType(stream.audioTrackType),
            )
        }
    }

    private fun subtitle(stream: NpSubtitlesStream): SubtitleTrack? {
        val url = stream.content
        if (!stream.isUrl || !url.startsWith(TIMED_TEXT_PREFIX)) return null
        return SubtitleTrack(
            withQueryParameter(url, "fmt", "vtt"),
            stream.languageTag.orEmpty(),
            stream.isAutoGenerated
        )
    }

    private fun mimeType(stream: Stream): String? = stream.format?.mimeType ?: run {
        Log.d(TAG) { "Dropped stream with unknown media format (itag ${stream.itagItem?.id ?: "unknown"})" }
        null
    }

    // NewPipe builds locales like zh_HANS (script in the country field); BCP-47 needs "zh-Hans".
    private fun languageTag(locale: Locale): String? {
        val country = locale.country
        val tag = if (country.length == SCRIPT_LENGTH && country.all(Char::isLetter)) {
            Locale.Builder().setLanguage(locale.language).setScript(country).build().toLanguageTag()
        } else {
            locale.toLanguageTag()
        }
        return tag.takeIf { it.isNotBlank() && it != "und" }
    }

    fun videoCodec(codec: String): VideoCodec? = when {
        codec.startsWith("av01") -> VideoCodec.AV1
        codec == "vp9" || codec.startsWith("vp09") -> VideoCodec.VP9
        codec.startsWith("avc1") -> VideoCodec.H264
        else -> null
    }

    // VP9 profile 2 (vp09.02.*, or NewPipe's bare "vp9" on the VP9.2 HDR itags 330–337), or AV1 with 10-bit depth
    // (av01.P.LLT.10…) on a YouTube HDR itag (694–702).
    private fun isHdr(codec: VideoCodec, codecString: String, itag: Int?): Boolean = when (codec) {
        VideoCodec.VP9 -> codecString.startsWith("vp09.02.") || (codecString == "vp9" && itag in VP9_HDR_ITAGS)
        VideoCodec.AV1 -> codecString.split('.').getOrNull(AV1_BIT_DEPTH_INDEX) == "10" &&
            (itag in HDR_ITAGS || itag in VP9_HDR_ITAGS)
        VideoCodec.H264 -> false
    }

    private fun trackType(type: NpAudioTrackType?): AudioTrackType? = when (type?.name) {
        "ORIGINAL" -> AudioTrackType.Original
        "DUBBED" -> AudioTrackType.Dubbed
        "DESCRIPTIVE" -> AudioTrackType.Descriptive
        "SECONDARY" -> AudioTrackType.Secondary
        else -> null
    }

    private fun range(start: Int, end: Int): LongRange? =
        if (start >= 0 && end >= 0 && end >= start) start.toLong()..end.toLong() else null

    private fun requestHeaders(urls: List<String>, visionOsUserAgent: String): Map<String, String> = buildMap {
        if (urls.any(YoutubeParsingHelper::isVisionOsStreamingUrl)) put("User-Agent", visionOsUserAgent)
        if (urls.any(YoutubeParsingHelper::isWebStreamingUrl)) {
            put("Origin", YOUTUBE_ORIGIN)
            put("Referer", "$YOUTUBE_ORIGIN/")
        }
    }

    private fun minExpire(urls: List<String>): Instant? = urls
        .mapNotNull { url -> queryParameter(url, "expire")?.toLongOrNull() ?: pathParameter(url, "expire") }
        .minOrNull()
        ?.let(Instant::fromEpochSeconds)

    private fun queryParameter(url: String, name: String): String? = try {
        Url(url).parameters[name]
    } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") e: RuntimeException) {
        null
    }

    // HLS/DASH manifest URLs carry parameters as path segments: …/expire/1700000000/…
    private fun pathParameter(url: String, name: String): Long? {
        val segments = url.substringBefore('?').split('/')
        val index = segments.indexOf(name)
        return if (index >= 0) segments.getOrNull(index + 1)?.toLongOrNull() else null
    }

    private fun withQueryParameter(url: String, name: String, value: String): String {
        val base = url.substringBefore('#')
        val query = base.substringAfter('?', "")
        val path = base.substringBefore('?')
        val kept = query.split('&').filter { it.isNotEmpty() && it.substringBefore('=') != name }
        return path + "?" + (kept + "$name=$value").joinToString("&")
    }
}
