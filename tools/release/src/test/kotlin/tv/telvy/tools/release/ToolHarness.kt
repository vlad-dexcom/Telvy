package tv.telvy.tools.release

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Path

/** Runs `release-tool` in-process with captured output. */
internal class ToolHarness(
    private val dir: Path,
    private val keys: List<String> = listOf(TestKeys.EmbeddedKey),
    private val baseUrl: String = PublicReleaseBaseUrl,
    /** No retries unless a test asks for them. */
    private val retryWindow: java.time.Duration = java.time.Duration.ZERO,
) {
    private val stdoutBytes = ByteArrayOutputStream()
    private val stderrBytes = ByteArrayOutputStream()
    val stdout: String get() = stdoutBytes.toString(Charsets.UTF_8)
    val stderr: String get() = stderrBytes.toString(Charsets.UTF_8)

    fun run(vararg args: String): Int {
        stdoutBytes.reset()
        stderrBytes.reset()
        val env = ReleaseEnvironment(
            stdout = PrintStream(stdoutBytes, true, Charsets.UTF_8),
            stderr = PrintStream(stderrBytes, true, Charsets.UTF_8),
            workingDir = dir,
            embeddedPublicKeys = keys,
            releaseBaseUrl = baseUrl,
            publicRetryWindow = retryWindow,
            publicRetryInterval = java.time.Duration.ofMillis(RetryIntervalMillis),
        )
        return run(args.toList(), env)
    }
}

private const val RetryIntervalMillis = 50L

internal object TestKeys {
    /** Any well-formed key; tests that verify signatures use their own [TestEd25519] key. */
    const val EmbeddedKey: String = "2X1FP7RTgq6AVDNr6Xjb0ZCRYH01hmj2kHhKTom9vmg="
}

internal fun sh(dir: File, vararg command: String): String {
    val process = ProcessBuilder(*command).directory(dir).redirectErrorStream(true).start()
    val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
    check(process.waitFor() == 0) { "${command.joinToString(" ")} failed:\n$output" }
    return output
}

internal fun git(dir: File, vararg args: String): String =
    sh(
        dir, "git", "-c", "user.email=test@example.invalid", "-c", "user.name=test", "-c", "commit.gpgsign=false",
        "-c", "tag.gpgsign=false", *args
    )
