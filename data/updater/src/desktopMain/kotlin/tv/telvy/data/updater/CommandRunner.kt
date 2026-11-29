package tv.telvy.data.updater

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal data class CommandResult(val exitCode: Int, val stdout: String, val stderr: String)

/** Runs external programs by argv list (never through a shell), so the OS checks are testable with fakes. */
internal interface CommandRunner {
    /** Blocking; waits at most [CommandTimeoutSeconds]. Output is capped at [MaxOutputBytes] per stream. */
    fun run(argv: List<String>, environment: Map<String, String> = emptyMap()): CommandResult

    /** Starts [argv] without waiting (installer hand-off); false if it could not be started. */
    fun start(argv: List<String>): Boolean
}

internal const val CommandTimeoutSeconds = 60L
internal const val MaxOutputBytes = 64 * 1024

internal object ProcessCommandRunner : CommandRunner {
    override fun run(argv: List<String>, environment: Map<String, String>): CommandResult {
        val process = startProcess(argv, environment) ?: return CommandResult(exitCode = -1, stdout = "", stderr = "")
        process.outputStream.close()
        var stdout = ""
        var stderr = ""
        val readers = listOf(
            thread(isDaemon = true) { stdout = process.inputStream.readCapped() },
            thread(isDaemon = true) { stderr = process.errorStream.readCapped() },
        )
        val finished = process.waitFor(CommandTimeoutSeconds, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        readers.forEach { it.join(TimeUnit.SECONDS.toMillis(1)) }
        return if (finished) CommandResult(process.exitValue(), stdout, stderr) else CommandResult(-1, "", "timeout")
    }

    @Suppress("SwallowedException") // A program that cannot be started counts as a failed check.
    private fun startProcess(argv: List<String>, environment: Map<String, String>): Process? = try {
        ProcessBuilder(argv).apply { environment().putAll(environment) }.start()
    } catch (e: IOException) {
        null
    }

    @Suppress("SwallowedException") // A missing installer is reported as InstallerUnavailable.
    override fun start(argv: List<String>): Boolean = try {
        ProcessBuilder(argv)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        true
    } catch (e: IOException) {
        false
    }

    /** Reads at most [MaxOutputBytes]; the rest is drained so the process never blocks on a full pipe. */
    private fun InputStream.readCapped(): String = use { input ->
        val kept = input.readNBytes(MaxOutputBytes)
        input.transferTo(java.io.OutputStream.nullOutputStream())
        kept.decodeToString()
    }
}
