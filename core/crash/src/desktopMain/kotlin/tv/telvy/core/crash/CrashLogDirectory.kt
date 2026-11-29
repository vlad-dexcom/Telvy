package tv.telvy.core.crash

import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.DateTimeException
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.time.Instant

/** File-level rules shared by the writer and [FileCrashLogs]: names, permissions, listing. */
internal object CrashLogDirectory {
    /** `crash-<yyyyMMdd'T'HHmmss'Z'>-<4 hex>.log`; nothing else in the directory is ever listed or deleted. */
    val FileName: Regex = Regex("""crash-(\d{8}T\d{6}Z)-[0-9a-f]{4}\.log""")

    /** Temp files [createTempFile] makes; a crash mid-write can leave one behind. */
    val TempFileName: Regex = Regex("""\.crash-[0-9]+\.tmp""")

    /** Temp files younger than this may belong to a write in progress (another app instance) and are kept. */
    val StaleTempAge: Duration = Duration.ofMinutes(1)

    val TimestampFormat: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

    private val posix: Boolean = "posix" in FileSystems.getDefault().supportedFileAttributeViews()

    private val DirectoryPermissions = PosixFilePermissions.fromString("rwx------")
    private val FilePermissions = PosixFilePermissions.fromString("rw-------")

    /** Creates [directory] (and parents) owner-only on POSIX and re-applies 0700 if it already existed. */
    fun create(directory: Path) {
        if (posix) {
            Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(DirectoryPermissions))
            Files.setPosixFilePermissions(directory, DirectoryPermissions)
        } else {
            Files.createDirectories(directory)
        }
    }

    fun createTempFile(directory: Path): Path = if (posix) {
        Files.createTempFile(directory, ".crash-", ".tmp", PosixFilePermissions.asFileAttribute(FilePermissions))
    } else {
        Files.createTempFile(directory, ".crash-", ".tmp")
    }

    /** Crash log files in [directory], newest first; empty if it does not exist. */
    fun list(directory: Path): List<CrashLogFile> {
        if (!Files.isDirectory(directory)) return emptyList()
        val files = Files.newDirectoryStream(directory).use { stream ->
            stream.filter { it.isRegularFile() && FileName.matches(it.name) }.mapNotNull(::describe)
        }
        return files.sortedWith(
            compareByDescending<Pair<CrashLogFile, Long>> { it.first.createdAt }
                .thenByDescending { it.second }
                .thenByDescending { it.first.path.name },
        ).map { it.first }
    }

    /** Deletes this writer's own leftover temp files older than [StaleTempAge]; nothing else. */
    fun deleteStaleTempFiles(directory: Path, now: java.time.Instant = java.time.Instant.now()) {
        if (!Files.isDirectory(directory)) return
        val stale = Files.newDirectoryStream(directory).use { stream ->
            stream.filter { it.isRegularFile() && TempFileName.matches(it.name) }.filter { path ->
                runCatching { path.getLastModifiedTime().toInstant().isBefore(now - StaleTempAge) }.getOrDefault(false)
            }
        }
        stale.forEach(::deleteQuietly)
    }

    fun deleteQuietly(path: Path) {
        try {
            Files.deleteIfExists(path)
        } catch (_: IOException) {
            // Left for the next rotation/clear.
        }
    }

    /** The file with the timestamp from its name, plus its mtime in nanoseconds as a tie-breaker. */
    private fun describe(path: Path): Pair<CrashLogFile, Long>? = try {
        val stamp = FileName.matchEntire(path.name)?.groupValues?.get(1) ?: return null
        val local = LocalDateTime.parse(stamp, TimestampFormat)
        val created = Instant.fromEpochSeconds(local.toEpochSecond(ZoneOffset.UTC))
        val modified = path.getLastModifiedTime().toInstant().let { it.epochSecond * NANOS + it.nano }
        CrashLogFile(path, created, path.fileSize()) to modified
    } catch (_: IOException) {
        null
    } catch (_: DateTimeException) {
        null
    }

    private const val NANOS = 1_000_000_000L
}
