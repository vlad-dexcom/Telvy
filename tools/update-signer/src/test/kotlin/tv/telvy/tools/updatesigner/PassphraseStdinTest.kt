package tv.telvy.tools.updatesigner

import org.junit.Rule
import org.junit.rules.TemporaryFolder
import tv.telvy.core.common.AppResult
import tv.telvy.data.updater.ManifestVerifier
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** release-ci AC-4: `update-signer sign --passphrase-stdin` (the CI exception to the console-only rule). */
class PassphraseStdinTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val passphrase = "stdin sentinel passphrase 7f3a9c"
    private val seed = ByteArray(KeyFile.SEED_BYTES) { (it * 5 + 1).toByte() }
    private val signArgs =
        arrayOf("sign", "--key", "release.key", "--manifest", "telvy-update.json", "--passphrase-stdin")

    /** Hands out what [StdinPassphrase] read and keeps the array, so the test can check that it was zeroed. */
    private class Recording(private val delegate: PassphraseConsole) : PassphraseConsole {
        val handedOut = mutableListOf<CharArray>()
        override fun readPassword(prompt: String): CharArray = delegate.readPassword(prompt).also { handedOut += it }
    }

    private fun stdin(text: String, terminal: Boolean = false) =
        Recording(StdinPassphrase(ByteArrayInputStream(text.encodeToByteArray())) { terminal })

    private fun prepare(): Pair<Path, SignerHarness> {
        val dir = temp.root.toPath()
        Files.writeString(dir.resolve("notes-en.txt"), "Fixes.\n")
        Files.write(dir.resolve("Telvy-1.2.3-arm64.dmg"), ByteArray(2048) { it.toByte() })
        val key = dir.resolve("release.key")
        Files.writeString(key, KeyFile.encode(seed, passphrase.toCharArray()))
        Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-------"))
        val harness = SignerHarness(dir)
        val manifest = harness.run(
            "manifest", "--version", "1.2.3", "--notes-en", "notes-en.txt",
            "--artifact", "macos:dmg:arm64:Telvy-1.2.3-arm64.dmg", "--out", "telvy-update.json",
        )
        assertEquals(0, manifest, harness.stderr)
        return dir to harness
    }

    private fun assertNoPassphrase(output: String) = assertFalse(passphrase in output, "output leaks the passphrase")

    @Test
    fun ac4SignsWithPipedPassphraseAndZeroesIt() {
        val (dir, harness) = prepare()
        val console = FakeConsole()
        val stdin = stdin("$passphrase\n")
        assertEquals(0, harness.run(console, stdin, *signArgs), harness.stderr)
        assertTrue(console.prompts.isEmpty(), "the terminal must not be asked")
        val manifest = Files.readAllBytes(dir.resolve("telvy-update.json"))
        val signature = Files.readAllBytes(dir.resolve("telvy-update.json.sig"))
        val verified = ManifestVerifier.verify(manifest, signature, listOf(Ed25519Keys.publicKey(seed)))
        assertIs<AppResult.Success<*>>(verified)
        assertEquals(1, stdin.handedOut.size)
        assertTrue(stdin.handedOut.single().all { it == 0.toChar() }, "the passphrase array must be zeroed")
        assertNoPassphrase(harness.stdout + harness.stderr)
    }

    @Test
    fun ac4ReadsUpToEofAndDropsCarriageReturn() {
        val (_, harness) = prepare()
        assertEquals(0, harness.run(FakeConsole(), stdin(passphrase), *signArgs), harness.stderr)
        assertEquals(0, harness.run(FakeConsole(), stdin("$passphrase\r\nignored"), *signArgs), harness.stderr)
    }

    @Test
    fun ac4RefusesTerminalAndEmptyStdin() {
        val (dir, harness) = prepare()
        assertEquals(1, harness.run(FakeConsole(), stdin("$passphrase\n", terminal = true), *signArgs))
        assertContains(harness.stderr, "refuses a terminal")
        assertEquals(1, harness.run(FakeConsole(), stdin(""), *signArgs))
        assertEquals(1, harness.run(FakeConsole(), stdin("\n$passphrase\n"), *signArgs))
        assertContains(harness.stderr, "empty passphrase")
        assertFalse(Files.exists(dir.resolve("telvy-update.json.sig")))
    }

    @Test
    fun ac4WrongPassphraseErrorContainsNoSecret() {
        val (dir, harness) = prepare()
        val sentinel = "wrong-sentinel-91c2e4d0"
        assertEquals(1, harness.run(FakeConsole(), stdin("$sentinel\n"), *signArgs))
        assertContains(harness.stderr, "wrong passphrase")
        assertFalse(sentinel in harness.stdout + harness.stderr)
        assertNoPassphrase(harness.stdout + harness.stderr)
        assertFalse(Files.exists(dir.resolve("telvy-update.json.sig")))
    }

    @Test
    fun ac4FlagIsRejectedOnKeygenAndPubkey() {
        val (dir, harness) = prepare()
        val stdin = stdin("$passphrase\n")
        assertEquals(2, harness.run(FakeConsole(), stdin, "keygen", "--out", "new.key", "--passphrase-stdin"))
        assertEquals(2, harness.run(FakeConsole(), stdin, "pubkey", "--key", "release.key", "--passphrase-stdin"))
        assertTrue(stdin.handedOut.isEmpty())
        assertFalse(Files.exists(dir.resolve("new.key")))
    }

    /** The real `main` in a child JVM: a non-terminal stdin; the workflow's environment variable is never read. */
    @Test
    fun ac4ProductionMainReadsPipeAndNeverTheEnvironment() {
        val (dir, _) = prepare()
        fun runMain(stdinText: String): Pair<Int, String> {
            val java = ProcessHandle.current().info().command().orElse("java")
            val process = ProcessBuilder(
                listOf(java, "-cp", System.getProperty("java.class.path"), "tv.telvy.tools.updatesigner.MainKt") +
                    signArgs,
            ).directory(dir.toFile()).redirectErrorStream(true).apply {
                environment()["TELVY_UPDATE_KEY_PASSPHRASE"] = passphrase
            }.start()
            process.outputStream.use { it.write(stdinText.encodeToByteArray()) }
            val output = process.inputStream.bufferedReader().readText()
            assertTrue(process.waitFor(2, TimeUnit.MINUTES))
            return process.exitValue() to output
        }

        val (emptyExit, emptyOutput) = runMain("")
        assertEquals(1, emptyExit, emptyOutput)
        assertContains(emptyOutput, "empty passphrase")
        assertFalse(File(dir.toFile(), "telvy-update.json.sig").exists())

        val (exit, output) = runMain("$passphrase\n")
        assertEquals(0, exit, output)
        assertTrue(File(dir.toFile(), "telvy-update.json.sig").exists())
        assertNoPassphrase(emptyOutput + output)
    }
}
