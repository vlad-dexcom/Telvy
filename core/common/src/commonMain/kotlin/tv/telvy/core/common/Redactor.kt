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
    )

    private val paramAlternation = sensitiveParams.joinToString("|")
    private val headerAlternation = sensitiveHeaders.joinToString("|") { Regex.escape(it) }

    // "Authorization: Bearer x", "-> Cookie: a=b", "Set-Cookie=[...]" — the value runs to the end of the line.
    private val headerRegex = Regex(
        """(?<![A-Za-z0-9_-])($headerAlternation)(\s*[:=]\s*)[^\r\n]*""",
        RegexOption.IGNORE_CASE,
    )

    // "?access_token=x", "&sig=x", "client_secret=x" (form body) — but not "monkey=x" or "api_key=x".
    private val paramRegex = Regex(
        """(?<![A-Za-z0-9_.-])($paramAlternation)=[^&\s#"',;]*""",
        RegexOption.IGNORE_CASE,
    )

    // JSON: "access_token": "x"  or  "code": 123
    private val jsonStringRegex = Regex(
        """("(?:$paramAlternation)"\s*:\s*)"(?:\\.|[^"\\])*"""",
        RegexOption.IGNORE_CASE,
    )
    private val jsonBareRegex = Regex(
        """("(?:$paramAlternation)"\s*:\s*)(?!["\s])[^,}\]\s]+""",
        RegexOption.IGNORE_CASE,
    )

    private val bearerRegex = Regex("""(?<![A-Za-z0-9_])(Bearer)\s+[A-Za-z0-9._~+/=-]+""", RegexOption.IGNORE_CASE)

    /** Masks secrets in free text: auth/cookie headers, sensitive query params, JSON fields, bearer tokens. */
    public fun redact(text: String): String {
        if (text.isEmpty()) return text
        var result = headerRegex.replace(text) { "${it.groupValues[1]}${it.groupValues[2]}$MASK" }
        result = bearerRegex.replace(result) { "${it.groupValues[1]} $MASK" }
        result = jsonStringRegex.replace(result) { "${it.groupValues[1]}\"$MASK\"" }
        result = jsonBareRegex.replace(result) { "${it.groupValues[1]}\"$MASK\"" }
        result = paramRegex.replace(result) { "${it.groupValues[1]}=$MASK" }
        return result
    }

    public fun isSensitiveHeader(name: String): Boolean = name.trim().lowercase() in sensitiveHeaders
}
