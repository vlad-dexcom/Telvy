package tv.telvy.tools.updatesigner

import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import tv.telvy.core.common.AppResult
import tv.telvy.data.updater.ManifestVerifier
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** AC-37: `update-signer` end-to-end with a fake console; throw-away keys in a temporary directory only. */
class UpdateSignerEndToEndTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val passphrase = "correct horse battery staple tv"
    private val apkCert = "ab".repeat(32)

    private fun Path.isPosix() = "posix" in fileSystem.supportedFileAttributeViews()

    private fun writeArtifacts(dir: Path) {
        Files.writeString(dir.resolve("notes-en.txt"), "Bug fixes.\n")
        Files.write(dir.resolve("telvy-1.2.3.apk"), ByteArray(4096) { it.toByte() })
        Files.write(dir.resolve("Telvy-1.2.3-x64.msi"), ByteArray(1000) { (it * 7).toByte() })
    }

    private fun SignerHarness.manifest(): Int = run(
        "manifest", "--version", "1.2.3", "--notes-en", "notes-en.txt",
        "--artifact", "android:apk:universal:telvy-1.2.3.apk",
        "--artifact", "windows:msi:x64:Telvy-1.2.3-x64.msi",
        "--apk-package", "tv.telvy", "--apk-version-code", "10203", "--apk-cert-sha256", apkCert,
        "--out", "telvy-update.json",
    )

    /** Every captured line of output must be free of the seed (hex and Base64) and of the passphrase. */
    private fun assertNoSecrets(harness: SignerHarness, seed: ByteArray) {
        val output = harness.stdout + harness.stderr
        for (secret in listOf(seed.toHex(), Base64.encode(seed), Base64.UrlSafe.encode(seed), passphrase)) {
            assertFalse(secret in output, "output leaks a secret")
        }
        assertFalse(seed.toHex().uppercase() in output.uppercase(), "output leaks the seed")
    }

    @Test
    fun ac37KeygenManifestSignVerifyEndToEnd() {
        val dir = temp.root.toPath()
        val harness = SignerHarness(dir)
        writeArtifacts(dir)

        val keygenConsole = FakeConsole(passphrase, passphrase)
        assertEquals(0, harness.run(keygenConsole, "keygen", "--out", "release.key"), harness.stderr)
        assertEquals(2, keygenConsole.prompts.size)
        val keyFile = dir.resolve("release.key")
        if (dir.isPosix()) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(keyFile)))
        }
        val keyText = Files.readString(keyFile)
        assertTrue(keyText.startsWith(KeyFile.HEADER + "\n"))
        val seed = KeyFile.decode(keyText, passphrase.toCharArray())
        val publicKey = Ed25519Keys.publicKey(seed)
        val publicKeyBase64 = Base64.encode(publicKey)
        val fingerprint = Ed25519Keys.fingerprint(publicKey)
        assertContains(harness.stdout, publicKeyBase64)
        assertContains(harness.stdout, fingerprint)

        assertEquals(0, harness.run(FakeConsole(passphrase), "pubkey", "--key", "release.key"), harness.stderr)
        assertEquals(0, harness.manifest(), harness.stderr)
        val signArgs = arrayOf("sign", "--key", "release.key", "--manifest", "telvy-update.json")
        assertEquals(0, harness.run(FakeConsole(passphrase), *signArgs))
        assertContains(harness.stdout, "Public key fingerprint (compare with the embedded key): $fingerprint")

        // The app's verifier accepts the tool's output.
        val manifestBytes = Files.readAllBytes(dir.resolve("telvy-update.json"))
        val sigBytes = Files.readAllBytes(dir.resolve("telvy-update.json.sig"))
        val verified = ManifestVerifier.verify(manifestBytes, sigBytes, listOf(publicKey))
        assertIs<AppResult.Success<*>>(verified)

        val verifyArgs = arrayOf("--manifest", "telvy-update.json", "--sig", "telvy-update.json.sig")
        assertEquals(0, harness.run("verify", "--public-key", publicKeyBase64, *verifyArgs, "--artifacts", "."))
        val embedded = SignerHarness(dir, embeddedKeys = listOf(Base64.encode(ByteArray(32) { 1 }), publicKeyBase64))
        assertEquals(0, embedded.run("verify", "--embedded", *verifyArgs), embedded.stderr)

        // One modified byte in an artifact → verify --artifacts fails.
        val apk = dir.resolve("telvy-1.2.3.apk")
        Files.write(apk, Files.readAllBytes(apk).also { it[100] = (it[100] + 1).toByte() })
        assertEquals(1, harness.run("verify", "--public-key", publicKeyBase64, *verifyArgs, "--artifacts", "."))
        assertContains(harness.stdout, "SHA-256 mismatch: telvy-1.2.3.apk")
        // A tampered manifest fails too.
        val tampered = manifestBytes.copyOf().also { it[it.size - 3] = '!'.code.toByte() }
        Files.write(dir.resolve("telvy-update.json"), tampered)
        assertEquals(1, harness.run("verify", "--public-key", publicKeyBase64, *verifyArgs))
        assertContains(harness.stderr, "SignatureInvalid")

        assertNoSecrets(harness, seed)
        assertNoSecrets(embedded, seed)
        seed.fill(0)
    }

    @Test
    fun ac37WrongPassphraseWritesNoFiles() {
        val dir = temp.root.toPath()
        val harness = SignerHarness(dir)
        writeArtifacts(dir)

        // keygen: mismatching repeat → no key file.
        assertEquals(1, harness.run(FakeConsole(passphrase, "$passphrase!"), "keygen", "--out", "a.key"))
        assertFalse(Files.exists(dir.resolve("a.key")))
        // keygen: too short → no key file.
        assertEquals(1, harness.run(FakeConsole("short", "short"), "keygen", "--out", "a.key"))
        assertFalse(Files.exists(dir.resolve("a.key")))

        val seed = ByteArray(KeyFile.SEED_BYTES) { (it + 1).toByte() }
        createKeyFile(dir.resolve("b.key"), seed)
        assertEquals(0, harness.manifest(), harness.stderr)
        val wrong = FakeConsole("wrong passphrase!!")
        assertEquals(1, harness.run(wrong, "sign", "--key", "b.key", "--manifest", "telvy-update.json"))
        assertContains(harness.stderr, "wrong passphrase")
        assertFalse(Files.exists(dir.resolve("telvy-update.json.sig")))
        assertNoSecrets(harness, seed)
    }

    @Test
    fun ac37KeygenRefusesToOverwrite() {
        val dir = temp.root.toPath()
        val harness = SignerHarness(dir)
        val existing = dir.resolve("release.key")
        Files.writeString(existing, "keep me")
        val console = FakeConsole(passphrase, passphrase)
        assertEquals(1, harness.run(console, "keygen", "--out", "release.key"))
        assertEquals("keep me", Files.readString(existing))
        assertTrue(console.prompts.isEmpty())
        assertContains(harness.stderr, "refusing to overwrite")
    }

    @Test
    fun ac37SignRefusesGroupReadableKeyFile() {
        val dir = temp.root.toPath()
        assumeTrue(dir.isPosix())
        val harness = SignerHarness(dir)
        writeArtifacts(dir)
        assertEquals(0, harness.manifest(), harness.stderr)
        val keyFile = dir.resolve("release.key")
        // Not a real key: the permission check runs before the file is read or a passphrase requested.
        Files.writeString(keyFile, KeyFile.HEADER + "\n")
        Files.setPosixFilePermissions(keyFile, PosixFilePermissions.fromString("rw-r--r--"))
        val console = FakeConsole(passphrase)
        assertEquals(1, harness.run(console, "sign", "--key", "release.key", "--manifest", "telvy-update.json"))
        assertContains(harness.stderr, "accessible by group/others")
        assertTrue(console.prompts.isEmpty())
        assertFalse(Files.exists(dir.resolve("telvy-update.json.sig")))
    }

    @Test
    fun ac37VerifyEmbeddedFailsWithoutEmbeddedKeys() {
        val dir = temp.root.toPath()
        val harness = SignerHarness(dir)
        Files.writeString(dir.resolve("m.json"), "{}")
        Files.writeString(dir.resolve("m.json.sig"), "")
        assertEquals(1, harness.run("verify", "--embedded", "--manifest", "m.json", "--sig", "m.json.sig"))
        assertContains(harness.stderr, "UpdateTrust.PUBLIC_KEYS is empty")
        assertEquals(2, harness.run("verify", "--manifest", "m.json", "--sig", "m.json.sig"))
    }

    @Test
    fun ac37SecretsAreNeverTakenFromArguments() {
        val harness = SignerHarness(temp.root.toPath())
        assertEquals(2, harness.run("keygen", "--out", "k.key", "--passphrase", passphrase))
        assertEquals(2, harness.run("sign", "--key", "k.key", passphrase))
        assertFalse(passphrase in harness.stdout + harness.stderr)
        assertFalse(Files.exists(temp.root.toPath().resolve("k.key")))
    }

    @Test
    fun ac37KeyFileRoundTripsAndRejectsTampering() {
        val seed = ByteArray(KeyFile.SEED_BYTES) { (it * 3).toByte() }
        val text = KeyFile.encode(seed, passphrase.toCharArray())
        assertContentEquals(seed, KeyFile.decode(text, passphrase.toCharArray()))
        val lines = text.split('\n')
        val otherHeader = (listOf("TELVY-ED25519-KEY-V2") + lines.drop(1)).joinToString("\n")
        assertFalse(runCatching { KeyFile.decode(otherHeader, passphrase.toCharArray()) }.isSuccess)
        assertFalse(passphrase in text || Base64.encode(seed) in text)
    }

    private fun createKeyFile(file: Path, seed: ByteArray) {
        Files.writeString(file, KeyFile.encode(seed, passphrase.toCharArray()))
        if (file.isPosix()) Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"))
    }
}
