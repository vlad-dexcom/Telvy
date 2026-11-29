package tv.telvy.data.youtube.newpipe

/**
 * Removes session identifiers from recorded exchanges (youtube-newpipe §3.4/AC-36): cookies, `Authorization`,
 * `visitorData`/`visitor_data` (keyed, as `serviceTrackingParams` key/value pairs, and as bare tokens, in plain,
 * JSON-escaped and URL-encoded form), `VISITOR_INFO1_LIVE`, and `ip`/`pot` values in URLs. Replay applies the same
 * scrubbing to request bodies before hashing them, so recorded and replayed requests match.
 */
internal object FixtureScrubber {
    const val PLACEHOLDER: String = "SCRUBBED"

    private val droppedHeaders = setOf("set-cookie", "cookie", "authorization", "x-goog-visitor-id")

    /**
     * A standalone base64url token encoding a protobuf whose field 1 is an 11-character ID (`0A 0B` → `Cgt`): the
     * shape of every visitor ID (`visitorData`). It also matches serialized video-ID entities, which are scrubbed too
     * (harmless for replay; no test reads them). Tokens embedded inside a longer base64 string are not standalone.
     * Boundaries include URL-encoded separators (`%3D`, `%22`, `%2C`, `%3A`).
     */
    val VisitorIdToken: Regex = Regex(
        """(?:(?<![A-Za-z0-9_%-])|(?<=%3[Dd])|(?<=%22)|(?<=%2[Cc])|(?<=%3[Aa]))Cgt[A-Za-z0-9_-]{11,}""" +
            """(?:%3[Dd]|=|\\u003[Dd])*""",
    )

    private val replacements = listOf(
        // serviceTrackingParams: {"key":"visitor_data","value":"…"}, plain and escaped.
        Regex(""""key"\s*:\s*"visitor_data"\s*,\s*"value"\s*:\s*"[^"]*"""") to
            """"key":"visitor_data","value":"$PLACEHOLDER"""",
        Regex("""\\"key\\"\s*:\s*\\"visitor_data\\"\s*,\s*\\"value\\"\s*:\s*\\"[^"\\]*\\"""") to
            """\\"key\\":\\"visitor_data\\",\\"value\\":\\"$PLACEHOLDER\\"""",
        // JSON fields, plain and escaped inside JSON strings.
        Regex(""""(visitorData|visitor_data)"\s*:\s*"[^"]*"""") to """"$1":"$PLACEHOLDER"""",
        Regex("""\\"(visitorData|visitor_data)\\"\s*:\s*\\"[^"\\]*\\"""") to """\\"$1\\":\\"$PLACEHOLDER\\"""",
        // Protobuf/JS config forms: "VISITOR_DATA":"…", "visitorData":… inside ytcfg.
        Regex(""""VISITOR_DATA"\s*:\s*"[^"]*"""") to """"VISITOR_DATA":"$PLACEHOLDER"""",
        Regex("""VISITOR_INFO1_LIVE=[^;&\s"\\]*""") to "VISITOR_INFO1_LIVE_SCRUBBED=$PLACEHOLDER",
        Regex("""VISITOR_INFO1_LIVE""") to "VISITOR_INFO1_LIVE_SCRUBBED",
        // URL parameters: query (?ip=…, \u0026ip=…, %26ip%3D…) and path (/ip/…/) forms.
        Regex("""((?:[?&]|\\u0026|%26)(?:ip|pot)(?:=|%3D))[^&\s"'\\%]*""", RegexOption.IGNORE_CASE) to "$1$PLACEHOLDER",
        Regex("""(/(?:ip|pot)/)[^/\s"'\\?]+""") to "$1$PLACEHOLDER",
    )

    fun scrubText(text: String): String = VisitorIdToken.replace(
        replacements.fold(text) { acc, (regex, replacement) -> regex.replace(acc, replacement) },
        PLACEHOLDER,
    )

    fun scrubHeaders(headers: Map<String, List<String>>): Map<String, List<String>> =
        headers.filterKeys { it.lowercase() !in droppedHeaders }
            .mapValues { (_, values) -> values.map(::scrubText) }

    /** Hash of the scrubbed request body; `null` without a body. */
    fun requestBodyHash(body: ByteArray?): String? =
        body?.let { FixtureFormat.sha256(scrubText(it.decodeToString()).encodeToByteArray()) }
}
