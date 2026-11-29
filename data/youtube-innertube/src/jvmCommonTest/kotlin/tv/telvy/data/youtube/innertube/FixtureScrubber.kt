package tv.telvy.data.youtube.innertube

/**
 * Removes account and session identifiers from recorded exchanges (spec §3.4, AC-31). Same approach as the
 * youtube-newpipe scrubber (keyed JSON fields in plain and JSON-escaped form, URL parameters, standalone visitor-ID
 * tokens), extended for account data: `visitorData`, `cpn`, `ei`, `plid`, `trackingParams`/`clickTrackingParams`,
 * `serializedShareEntity`, e-mail addresses, and the account's own name, channel ID and avatar URLs ([privateTerms]).
 * Headers are never stored, so `Authorization`, `Cookie` and `Set-Cookie` cannot reach a fixture.
 */
internal class FixtureScrubber(privateTerms: Collection<String>) {
    private val terms = privateTerms.filter { it.length >= MIN_TERM_LENGTH }.sortedByDescending { it.length }

    fun scrub(text: String): String {
        var result = terms.fold(text) { acc, term ->
            acc.replace(term, if (ChannelIdShape.matches(term)) CHANNEL_PLACEHOLDER else PLACEHOLDER)
        }
        result = keyedFields.fold(result) { acc, (regex, replacement) -> regex.replace(acc, replacement) }
        result = urlParams.replace(result) { "${it.groupValues[1]}$PLACEHOLDER" }
        result = Email.replace(result, EMAIL_PLACEHOLDER)
        return VisitorIdToken.replace(result, PLACEHOLDER)
    }

    companion object {
        const val PLACEHOLDER: String = "SCRUBBED"

        /** Keeps the shape of a channel ID so items of the account's own channel still parse. */
        const val CHANNEL_PLACEHOLDER: String = "UCSCRUBBED00000000000000"
        const val EMAIL_PLACEHOLDER: String = "SCRUBBED_EMAIL"
        private const val MIN_TERM_LENGTH = 3

        /** Keys whose values identify the session, the request or the account. */
        val ScrubbedKeys: List<String> = listOf(
            "visitorData",
            "visitor_data",
            "cpn",
            "ei",
            "plid",
            "trackingParams",
            "clickTrackingParams",
            "serializedShareEntity",
            "datasyncId",
            "email",
        )

        /** URL parameters with session identifiers (plain, `\u0026` and `%26` separated). */
        val ScrubbedParams: List<String> = listOf("cpn", "ei", "plid", "vm", "of", "uga", "visitor_data")

        /** A standalone base64url protobuf whose field 1 is an 11-character ID: the shape of every visitor ID. */
        val VisitorIdToken: Regex = Regex(
            """(?:(?<![A-Za-z0-9_%-])|(?<=%3[Dd])|(?<=%22)|(?<=%2[Cc])|(?<=%3[Aa]))Cgt[A-Za-z0-9_-]{11,}""" +
                """(?:%3[Dd]|=|\\u003[Dd])*""",
        )

        val Email: Regex = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")

        private val ChannelIdShape = Regex("UC[A-Za-z0-9_-]{22}")
        private val keyNames = ScrubbedKeys.joinToString("|")

        private val keyedFields = listOf(
            Regex(""""($keyNames)"\s*:\s*"[^"]*"""") to """"$1":"$PLACEHOLDER"""",
            Regex("""\\"($keyNames)\\"\s*:\s*\\"[^"\\]*\\"""") to """\\"$1\\":\\"$PLACEHOLDER\\"""",
            Regex(""""key"\s*:\s*"visitor_data"\s*,\s*"value"\s*:\s*"[^"]*"""") to
                """"key":"visitor_data","value":"$PLACEHOLDER"""",
        )

        private val urlParams = Regex(
            """((?:[?&]|\\u0026|%26)(?:${ScrubbedParams.joinToString("|")})(?:=|%3D))[^&\s"'\\%]*""",
        )
    }
}
