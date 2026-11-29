@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class) // Telvy pins one Media3 version

package tv.telvy.player.media3

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import tv.telvy.player.api.PlaybackItem
import tv.telvy.player.api.PlayerError

private val IoErrors = 2000..2999
private val ParsingErrors = 3000..3999
private val DecodingErrors = 4000..4999
private val ExpiredStatus = setOf(403, 410)
private val FormatErrors = setOf(
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
)

/** Lower-cased hosts of the item's own stream URLs (video/audio, hlsUrl, dashUrl). */
internal fun PlaybackItem.streamHosts(): Set<String> {
    val urls = streams.video.map { it.url } + streams.audio.map { it.url } +
        listOfNotNull(streams.hlsUrl, streams.dashUrl)
    return urls.mapNotNull { runCatching { java.net.URI(it).host?.lowercase() }.getOrNull() }.toSet()
}

/**
 * Spec §3.1 error table. 403/410 become [PlayerError.SourceExpired] only for requests to one of the item's stream
 * hosts. `detail` is built only from the error code name, the HTTP status and the request host — never from
 * exception messages, DataSpecs or URIs.
 */
internal fun PlaybackException.toPlayerError(streamHosts: Set<String>): PlayerError {
    val http = causes().filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
    val host = causes().filterIsInstance<HttpDataSource.HttpDataSourceException>().firstOrNull()
        ?.dataSpec?.uri?.host?.lowercase()
    val detail = buildString {
        append(errorCodeName)
        http?.let { append(" HTTP ").append(it.responseCode) }
        host?.let { append(" host ").append(it) }
    }
    val expired = http?.responseCode in ExpiredStatus && host in streamHosts
    return when {
        expired -> PlayerError.SourceExpired(detail)
        http != null || isNetworkError(errorCode) -> PlayerError.Network(detail)
        errorCode in FormatErrors || errorCode in ParsingErrors -> PlayerError.UnsupportedFormat(detail)
        errorCode in DecodingErrors -> PlayerError.Decoder(detail)
        else -> PlayerError.Unknown(detail)
    }
}

private fun isNetworkError(errorCode: Int): Boolean =
    errorCode in IoErrors || errorCode == PlaybackException.ERROR_CODE_TIMEOUT

private fun Throwable.causes(): Sequence<Throwable> = generateSequence(this) { it.cause.takeIf { c -> c !== it } }
