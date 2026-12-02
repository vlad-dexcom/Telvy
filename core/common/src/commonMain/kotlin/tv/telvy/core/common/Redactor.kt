package tv.telvy.core.common

/** Masks secrets in text before it is logged (plan §3.8). Used by [Log] and by the network logger. */
public object Redactor {
    public const val MASK: String = "[REDACTED]"

    private val sensitiveHeaders = setOf(
        "authorization",
        "proxy-authorization",
        "cookie",
        "set-cookie",
        "x-goog-visitor-id",
    )

    private val sensitiveParams = listOf(
        "access_token",
        "refresh_token",
        "id_token",
        "client_secret",
        "device_code",
        "code",
        "sig",
        "signature",
        "lsig",
        "pot",
        "key",
        // Signed GitHub release-asset redirect URLs (updater spec AC-36).
        "X-Amz-Signature",
        "X-Amz-Credential",
        "jwt",
        "token",
        // YouTube Lounge / DIAL (remote-control spec §3.9, AC-62).
        "screen_id",
        "screenId",
        "screen_ids",
        "lounge_token",
        "loungeToken",
        "loungeIdToken",
        "pairing_code",
        "pairingCode",
        "SID",
        "gsessionid",
        "AID",
        "ctt",
        "device_id",
        // The sender's per-screen device ID as stored (remote-sender §3.9, AC-S28).
        "deviceId",
    )

    private val paramNames = sensitiveParams.joinToString("|")
    private val headerNames = sensitiveHeaders.joinToString("|") { Regex.escape(it) }
    private val jsonKeys = "$paramNames|$headerNames"

    // JSON string value, closing quote optional (truncated excerpts): "access_token": "x"   {"Cookie": "SID=x"
    private val jsonStringRegex = Regex(
        """(?<!\\)("(?:$jsonKeys)"\s*:\s*)"(?:\\.|[^"\\])*"?""",
        RegexOption.IGNORE_CASE,
    )

    // Escaped JSON nested in a JSON string: {\"refresh_token\":\"x\"} (closing quote optional).
    private val escapedJsonRegex = Regex(
        """(\\"(?:$jsonKeys)\\"\s*:\s*)\\"(?:(?!\\").)*(?:\\")?""",
        RegexOption.IGNORE_CASE,
    )

    // JSON non-string value: "device_code": 12345
    private val jsonBareRegex = Regex(
        """("(?:$jsonKeys)"\s*:\s*)(?!["\s\\])[^,}\]\s]+""",
        RegexOption.IGNORE_CASE,
    )

    // "Authorization: Bearer x", "-> Cookie: a=b", "Set-Cookie=[...]" — the value runs to the end of the line.
    private val headerRegex = Regex(
        """(?<![A-Za-z0-9_-])($headerNames)(\s*[:=]\s*)[^\r\n]*""",
        RegexOption.IGNORE_CASE,
    )

    /*
     * Query/form parameters. The name must follow a separator: start, `?`, `&`, `;`, `#`, `/`, whitespace, quotes,
     * brackets, or the encoded forms YouTube uses for `&`/`?` (`\u0026`, `%26`, `\u003F`, `%3F`); `=` may be `%3D` or
     * `\u003d`. The value ends at the next separator (including `%26` and `\u0026`). "monkey=1" and "api_key=1" are
     * not matched.
     */
    private val paramRegex = Regex(
        """(^|[?&;#/\s"'(\[{,]|\\u0026|%26|\\u003f|%3f)($paramNames)(=|%3d|\\u003d)""" +
            """(?:(?!%26|\\u0026)[^&\s#"',;\\])*""",
        RegexOption.IGNORE_CASE,
    )

    private val bearerRegex = Regex("""(?<![A-Za-z0-9_])(Bearer)\s+[A-Za-z0-9._~+/=-]+""", RegexOption.IGNORE_CASE)

    /** Masks secrets in free text: auth/cookie headers, sensitive query params, JSON fields, bearer tokens. */
    public fun redact(text: String): String {
        if (text.isEmpty()) return text
        var result = jsonStringRegex.replace(text) { "${it.groupValues[1]}\"$MASK\"" }
        result = escapedJsonRegex.replace(result) { "${it.groupValues[1]}\\\"$MASK\\\"" }
        result = jsonBareRegex.replace(result) { "${it.groupValues[1]}\"$MASK\"" }
        result = headerRegex.replace(result) { "${it.groupValues[1]}${it.groupValues[2]}$MASK" }
        result = bearerRegex.replace(result) { "${it.groupValues[1]} $MASK" }
        result = paramRegex.replace(result) { match ->
            val (separator, name, equals) = match.destructured
            "$separator$name$equals$MASK"
        }
        return result
    }

    public fun isSensitiveHeader(name: String): Boolean = name.trim().lowercase() in sensitiveHeaders
}
