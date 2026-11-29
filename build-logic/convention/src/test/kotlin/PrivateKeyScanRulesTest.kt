import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Updater AC-39: tracked files are scanned for update-signer key files and PEM private keys. */
class PrivateKeyScanRulesTest {
    // Assembled at runtime so that this tracked file never matches the scan itself.
    private val dashes = "-".repeat(5)
    private val header = PrivateKeyScanRules.UPDATE_KEY_HEADER
    private val salt = "q83vEjRWeJq83vEjRWeJqw=="
    private val body = "MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQC7"

    private fun pem(type: String) = "${dashes}BEGIN $type$dashes\n$body\n${dashes}END $type$dashes\n"

    @Test
    fun ac39DetectsUpdateSignerKeyFile() {
        val keyFile = "$header\n$salt\nAQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=\n"
        assertEquals(listOf("release.key:1: update-signer key file"), PrivateKeyScanRules.check("release.key", keyFile))
        assertEquals(1, PrivateKeyScanRules.check("k", keyFile.replace("\n", "\r\n")).size)
        // Pasted into a source file or JSON with escaped newlines.
        assertEquals(1, PrivateKeyScanRules.check("k.kt", "val k = \"$header\\n$salt\"").size)
    }

    @Test
    fun ac39DetectsPemPrivateKeys() {
        for (type in listOf("PRIVATE KEY", "RSA PRIVATE KEY", "EC PRIVATE KEY", "ENCRYPTED PRIVATE KEY", "OPENSSH PRIVATE KEY")) {
            assertEquals(listOf("id:3: PEM private key"), PrivateKeyScanRules.check("id", "a\nb\n" + pem(type)), type)
        }
        val legacyEncrypted = "${dashes}BEGIN RSA PRIVATE KEY$dashes\nProc-Type: 4,ENCRYPTED\n"
        assertEquals(1, PrivateKeyScanRules.check("k", legacyEncrypted).size)
        val pgp = "${dashes}BEGIN PGP PRIVATE KEY BLOCK$dashes\n\nlQOYBF0000000000000000\n"
        assertEquals(1, PrivateKeyScanRules.check("k", pgp).size)
        val serviceAccount = """{"private_key": "${dashes}BEGIN PRIVATE KEY$dashes\n$body\n"}"""
        assertEquals(1, PrivateKeyScanRules.check("sa.json", serviceAccount).size)
    }

    @Test
    fun ac39MentionsAndPublicMaterialPass() {
        val harmless = listOf(
            "The key file starts with `$header`.",
            "const val HEADER: String = \"$header\"",
            "Files.writeString(keyFile, KeyFile.HEADER + \"\\n\")",
            "$header\n<Base64 salt>\n",
            "Look for a line like ${dashes}BEGIN PRIVATE KEY$dashes in the file.",
            "${dashes}BEGIN PRIVATE KEY$dashes\n...\n",
            pem("PUBLIC KEY"),
            pem("CERTIFICATE"),
        )
        harmless.forEach { assertTrue(PrivateKeyScanRules.check("doc.md", it).isEmpty(), it) }
    }
}
