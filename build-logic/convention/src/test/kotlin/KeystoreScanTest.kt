import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** packaging AC-6: checkNoPrivateKeys also refuses tracked keystores, by name and by content. */
class KeystoreScanTest {
    private val password = "fixture".toCharArray()

    private fun keystoreBytes(type: String): ByteArray {
        val store = KeyStore.getInstance(type)
        store.load(null, null)
        if (type != "JKS") {
            val entry = KeyStore.SecretKeyEntry(SecretKeySpec(ByteArray(16) { it.toByte() }, "AES"))
            store.setEntry("k", entry, KeyStore.PasswordProtection(password))
        }
        return ByteArrayOutputStream().also { store.store(it, password) }.toByteArray()
    }

    private fun git(dir: File, vararg args: String): String {
        val process = ProcessBuilder(listOf("git", "-c", "user.email=t@t", "-c", "user.name=t") + args)
            .directory(dir).redirectErrorStream(true).start()
        val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
        check(process.waitFor() == 0) { output }
        return output
    }

    /** A temporary git repository tracking [files]; returns the scan findings. */
    private fun scanFixture(files: Map<String, ByteArray>): List<String> {
        val repo = Files.createTempDirectory("scan").toFile()
        try {
            git(repo, "init", "-q")
            files.forEach { (path, bytes) -> File(repo, path).apply { parentFile.mkdirs() }.writeBytes(bytes) }
            git(repo, "add", "-f", ".")
            val tracked = git(repo, "ls-files", "-z").split('\u0000').filter { it.isNotEmpty() }
            return scanTrackedFiles(repo, tracked)
        } finally {
            repo.deleteRecursively()
        }
    }

    @Test
    fun packagingAc6TrackedKeystoreFileNamesFail() {
        val findings = scanFixture(
            mapOf("a/release.p12" to "x".toByteArray(), "b.JKS" to "x".toByteArray(), "c.keystore" to ByteArray(0),
                "d.pfx" to "x".toByteArray(), "README.md" to "keystore.jks mentioned".toByteArray()),
        )
        assertEquals(
            listOf("a/release.p12: keystore file (*.p12)", "b.JKS: keystore file (*.jks)",
                "c.keystore: keystore file (*.keystore)", "d.pfx: keystore file (*.pfx)"),
            findings.sorted(),
        )
    }

    @Test
    fun packagingAc6KeystoreContentFailsUnderAnyName() {
        val findings = scanFixture(
            mapOf(
                "res/raw/data.bin" to keystoreBytes("PKCS12"),
                "assets/empty.dat" to ByteArrayOutputStream().also {
                    KeyStore.getInstance("PKCS12").apply { load(null, null) }.store(it, password)
                }.toByteArray(),
                "legacy.txt" to keystoreBytes("JKS"),
                "ceks" to keystoreBytes("JCEKS"),
            ),
        )
        assertEquals(
            listOf("assets/empty.dat: PKCS#12 keystore content", "ceks: JCEKS keystore content",
                "legacy.txt: JKS keystore content", "res/raw/data.bin: PKCS#12 keystore content"),
            findings.sorted(),
        )
    }

    @Test
    fun packagingAc6OrdinaryBinariesAndTheRealRepositoryPass() {
        val certificateLike = byteArrayOf(0x30, 0x82.toByte(), 0x01, 0x0A, 0x30, 0x82.toByte(), 0x01, 0x02) + ByteArray(32)
        assertTrue(scanFixture(mapOf("cert.der" to certificateLike, "img.png" to ByteArray(64) { it.toByte() })).isEmpty())
        val root = File("../..").canonicalFile
        val tracked = git(root, "ls-files", "-z").split('\u0000').filter { it.isNotEmpty() }
        assertEquals(emptyList(), scanTrackedFiles(root, tracked))
    }

    @Test
    fun packagingAc6GitignoreCoversKeysAndDist() {
        val ignored = File("../../.gitignore").readLines().map { it.trim() }
        listOf("*.p12", "*.pfx", "*.jks", "*.keystore", "telvy-update.key", "dist/").forEach {
            assertTrue(it in ignored, "$it missing from .gitignore")
        }
    }
}
