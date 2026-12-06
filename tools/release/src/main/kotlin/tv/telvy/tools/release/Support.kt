package tv.telvy.tools.release

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Thrown for invalid command lines; leads to the usage text and exit code 2. */
internal class UsageException(message: String) : Exception(message)

/** A release check failed; the message is the reason (never a secret, never file contents). */
internal class CheckException(message: String) : Exception(message)

internal fun usageError(message: String): Nothing = throw UsageException(message)

internal fun fail(message: String): Nothing = throw CheckException(message)

/** `--name value` options and `--flag` switches; every option is single-valued, no positional arguments. */
internal class Options private constructor(private val values: Map<String, String>) {
    fun optional(name: String): String? = values[name]

    fun flag(name: String): Boolean = name in values

    fun required(name: String): String = optional(name) ?: usageError("missing --$name")

    companion object {
        fun parse(args: List<String>, names: Set<String>, flags: Set<String> = emptySet()): Options {
            val values = mutableMapOf<String, String>()
            var index = 0
            while (index < args.size) {
                val arg = args[index++]
                if (!arg.startsWith("--")) usageError("unexpected positional argument")
                val name = arg.removePrefix("--")
                if (name !in names && name !in flags) usageError("unknown option for this command")
                if (name in values) usageError("--$name given twice")
                values[name] = if (name in flags) "" else args.getOrNull(index++) ?: usageError("--$name needs a value")
            }
            return Options(values)
        }
    }
}

/** packaging §3.1: `MAJOR.MINOR.PATCH`, parts 0..99, no leading zeros; code = MAJOR*10000 + MINOR*100 + PATCH. */
internal data class ReleaseVersion(val text: String, val versionCode: Int) {
    val macBundleVersion: String get() = "1.0.$versionCode"

    companion object {
        private const val MajorFactor = 10_000
        private const val MinorFactor = 100
        private val Format = Regex("""(0|[1-9]\d?)\.(0|[1-9]\d?)\.(0|[1-9]\d?)""")

        fun parse(text: String): ReleaseVersion {
            val match = Format.matchEntire(text) ?: usageError("--version must be MAJOR.MINOR.PATCH (parts 0..99)")
            val (major, minor, patch) = match.destructured.toList().map(String::toInt)
            return ReleaseVersion(text, major * MajorFactor + minor * MinorFactor + patch)
        }
    }
}

private const val BufferBytes = 1 shl 16

internal val Sha256Hex: Regex = Regex("[0-9a-f]{64}")

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

internal fun sha256(file: Path): String {
    val digest = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(file).use { input ->
        val buffer = ByteArray(BufferBytes)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().toHex()
}

/** Reads the pinned release certificate SHA-256 (one line, 64 lower-case hex). */
internal fun readPin(file: Path): String {
    if (!Files.isRegularFile(file)) fail("pin file missing: $file")
    val lines = Files.readAllLines(file).filter { it.isNotEmpty() }
    val pin = lines.singleOrNull()
    if (pin == null || !Sha256Hex.matches(pin)) fail("pin file must hold one line of 64 lower-case hex: $file")
    return pin
}

internal class ProcessResult(val exitCode: Int, val output: String)

/** Runs [command] (stdout and stderr merged; [input] written to stdin, then closed); never through a shell. */
internal fun exec(
    command: List<String>,
    workingDir: Path? = null,
    input: String = "",
    environment: Map<String, String> = emptyMap(),
    timeoutMinutes: Long = 10,
): ProcessResult {
    val process = ProcessBuilder(command).redirectErrorStream(true)
        .apply { workingDir?.let { directory(it.toFile()) } }
        .apply { environment().putAll(environment) }
        .start()
    try {
        process.outputStream.use { it.write(input.toByteArray()) }
    } catch (ignored: java.io.IOException) {
        // The process exited (or closed stdin) before reading all of [input], e.g. hdiutil failing fast with
        // "Resource temporarily unavailable" under load: a broken pipe here, not a failure; its exit code and output
        // below decide, so callers can still retry on the output.
    }
    val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
    if (!process.waitFor(timeoutMinutes, TimeUnit.MINUTES)) {
        process.destroyForcibly()
        fail("${command.first()} timed out")
    }
    return ProcessResult(process.exitValue(), output)
}

/** Retries a check that fails with [CheckException]/[java.io.IOException] until [window] has passed. */
internal data class RetryPolicy(val window: java.time.Duration, val interval: java.time.Duration) {
    fun <T> run(log: java.io.PrintStream, check: () -> T): T {
        val deadline = System.nanoTime() + window.toNanos()
        while (true) {
            val failure = try {
                return check()
            } catch (e: CheckException) {
                e
            } catch (e: java.io.IOException) {
                e
            }
            if (System.nanoTime() + interval.toNanos() > deadline) throw failure
            log.println("not yet: ${failure.message}; retrying in ${interval.toMillis()} ms")
            Thread.sleep(interval.toMillis())
        }
    }

    companion object {
        private const val PublicWindowMinutes = 2L
        private const val PublicIntervalSeconds = 10L

        /** release-ci §3.2: `releases/latest` can point at the previous release for a while after publishing. */
        val PublicRelease = RetryPolicy(
            java.time.Duration.ofMinutes(PublicWindowMinutes),
            java.time.Duration.ofSeconds(PublicIntervalSeconds),
        )
    }
}
