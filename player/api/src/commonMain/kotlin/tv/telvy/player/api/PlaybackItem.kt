package tv.telvy.player.api

import tv.telvy.core.model.StreamInfo
import tv.telvy.core.model.VideoId

public data class MediaMetadata(
    val title: String,
    /** Channel name. */
    val artist: String?,
    /** `https` only. */
    val artworkUrl: String?,
) {
    /** Never prints [artworkUrl]. */
    override fun toString(): String =
        "MediaMetadata(title=$title, artist=$artist, artworkUrl=${artworkUrl?.let { UrlMask }})"
}

/**
 * One thing to play. Validated on construction (throws [IllegalArgumentException]):
 * - every URL reachable from it (video/audio/subtitle streams, hlsUrl, dashUrl, artworkUrl) is an absolute `https` URL;
 * - `isLive == true` requires `streams.hlsUrl` or `streams.dashUrl`;
 * - `isLive == false` requires at least one video and one audio stream;
 * - [headers] keys are in [ALLOWED_HEADERS] (case-insensitive) — never Authorization/Cookie — and values contain no
 *   line breaks. They default to [StreamInfo.requestHeaders]; engines send them only as [RequestHeaderPolicy] allows.
 *
 * toString() never prints URLs or header values.
 */
public class PlaybackItem(
    public val videoId: VideoId,
    public val streams: StreamInfo,
    public val isLive: Boolean,
    public val metadata: MediaMetadata,
    headers: Map<String, String> = streams.requestHeaders,
) {
    /** Defensive copy: validated below, so it cannot be changed later through the caller's mutable map. */
    public val headers: Map<String, String> = headers.toMap()

    init {
        streams.video.forEachIndexed { i, s -> requireHttps(s.url, "video[$i]") }
        streams.audio.forEachIndexed { i, s -> requireHttps(s.url, "audio[$i]") }
        streams.subtitles.forEachIndexed { i, s -> requireHttps(s.url, "subtitles[$i]") }
        streams.hlsUrl?.let { requireHttps(it, "hlsUrl") }
        streams.dashUrl?.let { requireHttps(it, "dashUrl") }
        metadata.artworkUrl?.let { requireHttps(it, "artworkUrl") }
        if (isLive) {
            require(streams.hlsUrl != null || streams.dashUrl != null) { "Live item needs hlsUrl or dashUrl" }
        } else {
            require(streams.video.isNotEmpty()) { "VOD item needs a video stream" }
            require(streams.audio.isNotEmpty()) { "VOD item needs an audio stream" }
        }
        headers.forEach { (name, value) ->
            require(ALLOWED_HEADERS.any { it.equals(name, ignoreCase = true) }) { "Header not allowed: $name" }
            require('\r' !in value && '\n' !in value) { "Invalid value for header $name" }
        }
    }

    override fun toString(): String = "PlaybackItem(videoId=$videoId, isLive=$isLive, metadata=$metadata, " +
        "streams=$streams, headers=${headers.keys})"

    public companion object {
        public val ALLOWED_HEADERS: Set<String> = setOf("User-Agent", "Referer", "Origin")
    }
}

private fun requireHttps(url: String, field: String) {
    require(httpsHostOf(url) != null) { "$field must be an absolute https URL" }
}
