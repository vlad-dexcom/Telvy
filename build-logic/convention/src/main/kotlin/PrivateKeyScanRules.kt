/**
 * Updater AC-39: no private key is ever committed. Finds an `update-signer` key file or a PEM/OpenSSH/PGP private key
 * in a tracked file — also when embedded in a string with escaped newlines (e.g. a service-account JSON).
 *
 * A finding needs the header **followed by key material** (a line break, then Base64 or a PEM `Name: value`
 * header), so documentation and code that merely mention a header do not match. The header strings are assembled
 * from parts so that this file and its test never match themselves.
 */
object PrivateKeyScanRules {
    /** First line of an `update-signer` encrypted key file. */
    val UPDATE_KEY_HEADER: String = "TELVY-ED25519" + "-KEY-V1"

    /** Files above this size are not scanned (keys are a few KiB; tracked binaries can be large). */
    const val MAX_SCANNED_BYTES: Long = 32L * 1024 * 1024

    private const val DASHES = "-----"
    private const val NEWLINE = """(?:\r?\n|(?:\\r)?\\n)"""
    private const val KEY_MATERIAL = """$NEWLINE$NEWLINE?(?:[A-Za-z0-9+/=]{16}|[A-Za-z-]+: )"""

    private val patterns = listOf(
        "update-signer key file" to Regex(Regex.escape(UPDATE_KEY_HEADER) + KEY_MATERIAL),
        "PEM private key" to Regex(DASHES + "BEGIN (?:[A-Z0-9]+ )*PRIVATE KEY(?: BLOCK)?" + DASHES + KEY_MATERIAL),
    )

    /** Returns one `path:line: kind` entry per finding in [content] (decode files as ISO-8859-1: lossless). */
    fun check(path: String, content: String): List<String> = patterns.flatMap { (kind, regex) ->
        regex.findAll(content).map { match ->
            val line = content.substring(0, match.range.first).count { it == '\n' } + 1
            "$path:$line: $kind"
        }.toList()
    }
}
