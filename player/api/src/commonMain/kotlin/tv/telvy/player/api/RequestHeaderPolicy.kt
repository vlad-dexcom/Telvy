package tv.telvy.player.api

/**
 * Decides which [PlaybackItem.headers] go with a media request (normative; engines must use it for every request,
 * including redirects, and must not re-implement it).
 *
 * Headers are returned only for absolute `https` requests whose host equals (case-insensitive) the host of one of the
 * item's own stream URLs (video/audio streams, `hlsUrl`, `dashUrl`). Subtitle and artwork requests, other hosts and
 * redirects to other hosts get no item headers.
 */
public object RequestHeaderPolicy {
    @Suppress("ReturnCount") // guard clauses
    public fun headersFor(item: PlaybackItem, requestUrl: String): Map<String, String> {
        if (item.headers.isEmpty()) return emptyMap()
        val host = httpsHostOf(requestUrl) ?: return emptyMap()
        val streams = item.streams
        val streamUrls = streams.video.map { it.url } + streams.audio.map { it.url } +
            listOfNotNull(streams.hlsUrl, streams.dashUrl)
        return if (streamUrls.any { httpsHostOf(it) == host }) item.headers else emptyMap()
    }
}
