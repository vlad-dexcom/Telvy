package tv.telvy.tools.updatesigner

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** Fake terminal: hands out queued passphrases and records the prompts. */
internal class FakeConsole(vararg passphrases: String) : PassphraseConsole {
    private val queue = ArrayDeque(passphrases.toList())
    val prompts = mutableListOf<String>()

    override fun readPassword(prompt: String): CharArray {
        prompts += prompt
        return queue.removeFirstOrNull()?.toCharArray() ?: throw SignerException("no passphrase entered")
    }
}

/** Runs commands in [dir] and accumulates everything printed, so tests can check that no secret ever appears. */
internal class SignerHarness(val dir: Path, private val embeddedKeys: List<String> = emptyList()) {
    private val stdoutBytes = ByteArrayOutputStream()
    private val stderrBytes = ByteArrayOutputStream()
    val clock: Clock = Clock.fixed(Instant.parse("2026-11-29T15:23:39.616Z"), ZoneOffset.UTC)

    val stdout: String get() = stdoutBytes.toString(Charsets.UTF_8)
    val stderr: String get() = stderrBytes.toString(Charsets.UTF_8)

    fun run(console: PassphraseConsole, vararg args: String): Int = run(console, FakeConsole(), *args)

    fun run(console: PassphraseConsole, stdin: PassphraseConsole, vararg args: String): Int = run(
        args.toList(),
        SignerEnvironment(
            console = console,
            stdout = PrintStream(stdoutBytes, true, Charsets.UTF_8),
            stderr = PrintStream(stderrBytes, true, Charsets.UTF_8),
            workingDir = dir,
            clock = clock,
            embeddedPublicKeys = embeddedKeys,
            stdinPassphrase = stdin,
        ),
    )

    fun run(vararg args: String): Int = run(FakeConsole(), *args)
}
