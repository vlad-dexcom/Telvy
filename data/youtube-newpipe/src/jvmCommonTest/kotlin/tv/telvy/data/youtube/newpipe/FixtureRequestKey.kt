package tv.telvy.data.youtube.newpipe

import java.net.URLDecoder

/**
 * How [FixtureDownloader] and [FixtureRecorder] decide that a request is "the same" as a recorded one (spec §8.11
 * fixture policy). Requests are matched on method, URL and request body, but only on their significant parts, so
 * replay does not depend on the time of the run or on per-request nonces:
 *
 * - URL: scheme, host and path, plus only the query parameters in [significantQueryParameters], in their original
 *   order. Every other parameter is dropped from the key: nonces (`t`), session/expiry tokens copied from earlier
 *   responses (`expire`, `signature`, `ei`, `ip`, `pot`, …) and anything new NewPipe starts sending.
 * - Body: [FixtureScrubber]-scrubbed, with the values of [volatileBodyFields] (the content playback nonce `cpn`)
 *   replaced by a placeholder, then hashed.
 */
internal object FixtureRequestKey {
    /** Query parameters that select what is requested; all others are ignored when matching. */
    val significantQueryParameters: Set<String> = setOf(
        // InnerTube (youtubei/v1/*)
        "prettyPrint", "alt", "\$fields", "id", "key",
        // Search suggestions (complete/search)
        "client", "ds", "gl", "hl", "q", "xhr",
        // Timed text (api/timedtext)
        "v", "lang", "tlang", "kind", "fmt", "caps",
    )

    /** JSON fields of request bodies that carry a fresh random value per request. */
    val volatileBodyFields: Set<String> = setOf("cpn")

    private const val VOLATILE = "VOLATILE"

    private val volatileBodyField = Regex(
        """("(?:${volatileBodyFields.joinToString("|")})"\s*:\s*")[^"]*(")""",
    )

    fun url(url: String): String {
        val scrubbed = FixtureScrubber.scrubText(url)
        val queryStart = scrubbed.indexOf('?')
        if (queryStart < 0) return scrubbed
        val significant = scrubbed.substring(queryStart + 1).split('&').filter { parameter ->
            val name = parameter.substringBefore('=')
            URLDecoder.decode(name, Charsets.UTF_8) in significantQueryParameters
        }
        val base = scrubbed.substring(0, queryStart)
        return if (significant.isEmpty()) base else "$base?${significant.joinToString("&")}"
    }

    /** Hash of the scrubbed, nonce-normalised request body; `null` without a body. */
    fun bodyHash(body: ByteArray?): String? = body?.let {
        val normalised = volatileBodyField.replace(FixtureScrubber.scrubText(it.decodeToString()), "$1$VOLATILE$2")
        FixtureFormat.sha256(normalised.encodeToByteArray())
    }

    fun matches(exchange: Exchange, method: String, url: String, bodyHash: String?): Boolean =
        exchange.method == method && url(exchange.url) == url && exchange.requestBodySha256 == bodyHash
}
