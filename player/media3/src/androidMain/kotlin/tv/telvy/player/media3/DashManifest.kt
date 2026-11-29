@file:Suppress("TooManyFunctions") // small private XML builders for one manifest

package tv.telvy.player.media3

import tv.telvy.core.model.AudioStream
import tv.telvy.core.model.VideoCodec
import tv.telvy.core.model.VideoStream
import tv.telvy.player.api.Selection
import kotlin.time.Duration

/** True if every selected stream can be described with DASH `SegmentBase` (spec §3.1). */
internal fun Selection.hasSegmentRanges(): Boolean {
    val audio = audio ?: return false
    return video.isNotEmpty() &&
        video.all { it.initRange != null && it.indexRange != null && it.mimeType.isNotBlank() } &&
        audio.initRange != null && audio.indexRange != null && audio.mimeType.isNotBlank()
}

/**
 * Static on-demand MPD for a VOD [Selection] (spec §3.1): one video AdaptationSet with exactly `selection.video` in
 * order, one audio AdaptationSet with `selection.audio`. Every attribute value and BaseURL is XML-escaped, so a URL
 * cannot inject markup. Contains no request headers; never logged.
 */
internal fun buildDashManifest(selection: Selection, duration: Duration? = null): String {
    val audio = requireNotNull(selection.audio) { "VOD selection without audio" }
    require(selection.hasSegmentRanges()) { "Selection without segment ranges" }
    return buildString {
        append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        append("""<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" minBufferTime="PT1.5S"""")
        append(""" profiles="urn:mpeg:dash:profile:isoff-on-demand:2011"""")
        if (duration != null) append(""" mediaPresentationDuration="${isoSeconds(duration)}"""")
        append(">\n<Period>\n")
        append("""<AdaptationSet id="0" contentType="video" subsegmentAlignment="true">""").append('\n')
        selection.video.forEachIndexed { i, stream -> appendVideo(i, stream) }
        append("</AdaptationSet>\n")
        append("""<AdaptationSet id="1" contentType="audio" subsegmentAlignment="true"""")
        audio.language?.let { append(""" lang="${xml(it)}"""") }
        append(">\n")
        appendAudio(audio)
        append("</AdaptationSet>\n</Period>\n</MPD>\n")
    }
}

private fun StringBuilder.appendVideo(index: Int, stream: VideoStream) {
    append("""<Representation id="v$index"""")
    append(""" mimeType="${xml(baseMimeType(stream.mimeType))}"""")
    append(""" codecs="${xml(codecsOf(stream))}"""")
    append(""" bandwidth="${stream.bitrate}" width="${stream.width}" height="${stream.height}"""")
    append(""" frameRate="${stream.fps}">""").append('\n')
    appendSegment(stream.url, checkNotNull(stream.initRange), checkNotNull(stream.indexRange))
    append("</Representation>\n")
}

private fun StringBuilder.appendAudio(stream: AudioStream) {
    append("""<Representation id="a0"""")
    append(""" mimeType="${xml(baseMimeType(stream.mimeType))}"""")
    append(""" codecs="${xml(codecsOf(stream))}"""")
    append(""" bandwidth="${stream.bitrate}">""").append('\n')
    appendSegment(stream.url, checkNotNull(stream.initRange), checkNotNull(stream.indexRange))
    append("</Representation>\n")
}

private fun StringBuilder.appendSegment(url: String, init: LongRange, index: LongRange) {
    append("<BaseURL>").append(xml(url)).append("</BaseURL>\n")
    append("""<SegmentBase indexRange="${index.first}-${index.last}">""")
    append("""<Initialization range="${init.first}-${init.last}"/></SegmentBase>""").append('\n')
}

/** `codecs` parameter of the MIME type if present, else the RFC 6381 codec family of [VideoStream.codec]. */
internal fun codecsOf(stream: VideoStream): String = codecsParameter(stream.mimeType) ?: when (stream.codec) {
    VideoCodec.AV1 -> "av01"
    VideoCodec.VP9 -> "vp9"
    VideoCodec.H264 -> "avc1"
}

/** `codecs` parameter of the MIME type if present, else [AudioStream.codecName] (`opus`, `mp4a.40.2`). */
internal fun codecsOf(stream: AudioStream): String = codecsParameter(stream.mimeType) ?: stream.codecName

internal fun baseMimeType(mimeType: String): String = mimeType.substringBefore(';').trim()

private fun codecsParameter(mimeType: String): String? = mimeType.split(';').drop(1)
    .map { it.trim() }
    .firstOrNull { it.startsWith("codecs=", ignoreCase = true) }
    ?.substringAfter('=')?.trim()?.trim('"')?.takeIf { it.isNotEmpty() }

private fun isoSeconds(duration: Duration): String =
    "PT%.3fS".format(java.util.Locale.ROOT, duration.toDouble(kotlin.time.DurationUnit.SECONDS))

/**
 * XML 1.0 escaping for text and attribute values. Other control characters cannot be represented faithfully, so
 * they are rejected (IllegalArgumentException) rather than silently dropped; the caller then uses the progressive path.
 */
internal fun xml(value: String): String = buildString(value.length) {
    for (c in value) {
        when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&apos;")
            '\t', '\n', '\r' -> append("&#").append(c.code).append(';')
            else -> {
                require(c >= ' ') { "Control character in MPD value" }
                append(c)
            }
        }
    }
}
