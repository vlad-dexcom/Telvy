package tv.telvy.core.crash

import java.io.PrintWriter
import java.io.StringWriter
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.toJavaInstant

/** Writes crash logs; used by DesktopCrashReporting and the uncaught-exception handler. */
public class LocalCrashLogWriter(
    directory: Path,
    private val appVersion: String,
    private val clock: Clock = Clock.System,
    private val maxFiles: Int = DEFAULT_MAX_FILES,
    private val maxFileBytes: Int = DEFAULT_MAX_FILE_BYTES,
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
) {
    internal val directory: Path = directory

    /** Test seam (AC-13): runs after the temp file is written, before the atomic rename. */
    internal var beforeCommit: (Path) -> Unit = {}

    /** Synchronous and safe to call on a dying thread; never throws; returns the written file or null. */
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    public fun write(thread: Thread, throwable: Throwable, fatal: Boolean): Path? = synchronized(this) {
        try {
            CrashLogDirectory.create(directory)
            val path = commit(truncate(render(thread, throwable, fatal)))
            rotate()
            path
        } catch (e: Throwable) {
            null
        }
    }

    private fun render(thread: Thread, throwable: Throwable, fatal: Boolean): String {
        val home = System.getProperty("user.home")
        val trace = StringWriter().also { CrashSanitizer.sanitize(throwable, home).printStackTrace(PrintWriter(it)) }
        fun prop(name: String) = CrashSanitizer.sanitizeText(System.getProperty(name).orEmpty(), home)
        return buildString {
            append("Telvy ").append(CrashSanitizer.sanitizeText(appVersion, home)).append(" (Desktop)\n")
            append("Time: ").append(clock.now().toString()).append('\n')
            append("OS: ").append(prop("os.name")).append(' ').append(prop("os.version")).append(' ')
                .append(prop("os.arch")).append('\n')
            append("Java: ").append(prop("java.version")).append(" (").append(prop("java.vendor")).append(")\n")
            append("Thread: ").append(CrashSanitizer.sanitizeText(thread.name, home)).append('\n')
            append("Fatal: ").append(fatal).append("\n\n")
            append(trace.toString())
        }
    }

    /** UTF-8 bytes of [text], cut on a character boundary to [maxFileBytes] and ending with [TRUNCATED]. */
    private fun truncate(text: String): ByteArray {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxFileBytes) return bytes
        val suffix = TRUNCATED.toByteArray(Charsets.UTF_8)
        var end = (maxFileBytes - suffix.size).coerceAtLeast(0)
        // Never split a multi-byte character: back off over UTF-8 continuation bytes (10xxxxxx).
        while (end > 0 && (bytes[end].toInt() and CONTINUATION_MASK) == CONTINUATION_BITS) end--
        return bytes.copyOf(end) + suffix
    }

    /** Temp file (0600) → fsync → atomic rename; the temp file is removed on any failure. */
    private fun commit(content: ByteArray): Path {
        val temp = CrashLogDirectory.createTempFile(directory)
        try {
            FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use { channel ->
                val buffer = ByteBuffer.wrap(content)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            beforeCommit(temp)
            val stamp = CrashLogDirectory.TimestampFormat.format(clock.now().toJavaInstant())
            repeat(NAME_ATTEMPTS) {
                val target = directory.resolve("crash-$stamp-%04x.log".format(Random.nextInt(HEX_RANGE)))
                if (!Files.exists(target)) {
                    return Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE)
                }
            }
            error("no free crash log name")
        } finally {
            CrashLogDirectory.deleteQuietly(temp)
        }
    }

    /** Keeps the newest files while at most [maxFiles] and [maxTotalBytes]; deletes only crash log files. */
    private fun rotate() {
        CrashLogDirectory.deleteStaleTempFiles(directory)
        var count = 0
        var total = 0L
        for (file in CrashLogDirectory.list(directory)) {
            if (count < maxFiles && total + file.sizeBytes <= maxTotalBytes) {
                count++
                total += file.sizeBytes
            } else {
                CrashLogDirectory.deleteQuietly(file.path)
            }
        }
    }

    private companion object {
        const val DEFAULT_MAX_FILES = 20
        const val DEFAULT_MAX_FILE_BYTES = 256 * 1024
        const val DEFAULT_MAX_TOTAL_BYTES = 2L * 1024 * 1024
        const val TRUNCATED = "…[truncated]"
        const val CONTINUATION_MASK = 0xC0
        const val CONTINUATION_BITS = 0x80
        const val HEX_RANGE = 0x10000
        const val NAME_ATTEMPTS = 16
    }
}
