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

    /** packaging AC-6: keystore files must never be tracked, whatever they contain. */
    val KEYSTORE_EXTENSIONS: Set<String> = setOf("jks", "keystore", "p12", "pfx")

    /**
     * packaging AC-6: all findings for one tracked file — a keystore file name ([KEYSTORE_EXTENSIONS]), keystore
     * content under any name ([keystoreKind]) and the text patterns of [check].
     */
    fun checkFile(path: String, bytes: ByteArray): List<String> {
        val extension = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
        val byName = if (extension in KEYSTORE_EXTENSIONS) listOf("$path: keystore file (*.$extension)") else emptyList()
        val byContent = keystoreKind(bytes)?.let { listOf("$path: $it") }.orEmpty()
        return byName + byContent + check(path, String(bytes, Charsets.ISO_8859_1))
    }

    /** Recognises JKS, JCEKS and PKCS#12 (DER `PFX`: version 3, then a PKCS#7 `data` content) keystores. */
    fun keystoreKind(bytes: ByteArray): String? {
        if (bytes.startsWith(JKS_MAGIC)) return "JKS keystore content"
        if (bytes.startsWith(JCEKS_MAGIC)) return "JCEKS keystore content"
        return if (isPkcs12(bytes)) "PKCS#12 keystore content" else null
    }

    private fun isPkcs12(bytes: ByteArray): Boolean {
        if (bytes.size < PKCS12_MIN_SIZE || bytes[0] != DER_SEQUENCE) return false
        val lengthBytes = derLengthSize(bytes[1]) ?: return false
        val version = 2 + lengthBytes
        if (!bytes.regionMatches(version, PKCS12_VERSION)) return false
        val contentInfo = version + PKCS12_VERSION.size
        if (bytes.getOrNull(contentInfo) != DER_SEQUENCE) return false
        val oid = contentInfo + 2 + (derLengthSize(bytes[contentInfo + 1]) ?: return false)
        return bytes.regionMatches(oid, PKCS7_DATA_OID)
    }

    /** Number of bytes after the first length byte of a DER length (`0x81..0x84` long form). */
    private fun derLengthSize(first: Byte): Int? {
        val value = first.toInt() and 0xFF
        return when {
            value < 0x80 -> 0
            value in 0x81..0x84 -> value - 0x80
            else -> null
        }
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean = regionMatches(0, prefix)

    private fun ByteArray.regionMatches(offset: Int, expected: ByteArray): Boolean =
        offset >= 0 && offset + expected.size <= size && expected.indices.all { this[offset + it] == expected[it] }

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private val JKS_MAGIC = bytes(0xFE, 0xED, 0xFE, 0xED)
    private val JCEKS_MAGIC = bytes(0xCE, 0xCE, 0xCE, 0xCE)
    private const val DER_SEQUENCE: Byte = 0x30
    private const val PKCS12_MIN_SIZE = 24
    private val PKCS12_VERSION = bytes(0x02, 0x01, 0x03)

    /** OID 1.2.840.113549.1.7.1 (pkcs7-data). */
    private val PKCS7_DATA_OID = bytes(0x06, 0x09, 0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x07, 0x01)

    /** Returns one `path:line: kind` entry per finding in [content] (decode files as ISO-8859-1: lossless). */
    fun check(path: String, content: String): List<String> = patterns.flatMap { (kind, regex) ->
        regex.findAll(content).map { match ->
            val line = content.substring(0, match.range.first).count { it == '\n' } + 1
            "$path:$line: $kind"
        }.toList()
    }
}
