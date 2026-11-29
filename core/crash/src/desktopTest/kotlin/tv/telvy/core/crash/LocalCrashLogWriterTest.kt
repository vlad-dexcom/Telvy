package tv.telvy.core.crash

import tv.telvy.core.testing.FakeClock
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectories
import kotlin.io.path.fileSize
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

@Suppress("TooManyFunctions")
class LocalCrashLogWriterTest {
    private val root: Path = Files.createTempDirectory("telvy-crash")
    private val dir: Path = root.resolve("logs").resolve("crashes")
    private val clock = FakeClock(Instant.parse("2026-11-29T10:11:12Z"))
    private val posix = "posix" in FileSystems.getDefault().supportedFileAttributeViews()

    @AfterTest
    fun tearDown() {
        if (posix) {
            val all = PosixFilePermissions.fromString("rwx------")
            Files.walk(root).forEach { runCatching { Files.setPosixFilePermissions(it, all) } }
        }
        root.toFile().deleteRecursively()
    }

    private fun writer(maxFiles: Int = 20, maxFileBytes: Int = 256 * 1024, maxTotalBytes: Long = 2L * 1024 * 1024) =
        LocalCrashLogWriter(dir, "1.2.3", clock, maxFiles, maxFileBytes, maxTotalBytes)

    private fun crashFiles() = if (Files.exists(dir)) dir.listDirectoryEntries("crash-*.log") else emptyList()

    /** AC-11 (format): §3.1 header, then the sanitized trace; the name follows crash-<UTC stamp>-<hex>.log. */
    @Test
    fun ac11FileHasHeaderAndSanitizedTrace() {
        val path = writer().write(Thread("worker"), IllegalStateException("access_token=abc"), fatal = true)!!
        assertTrue(Regex("""crash-20261129T101112Z-[0-9a-f]{4}\.log""").matches(path.name), path.name)
        val lines = path.readText().lines()
        assertEquals("Telvy 1.2.3 (Desktop)", lines[0])
        assertEquals("Time: 2026-11-29T10:11:12Z", lines[1])
        assertTrue(lines[2].startsWith("OS: ${System.getProperty("os.name")} "))
        assertTrue(lines[3].startsWith("Java: ${System.getProperty("java.version")} ("))
        assertEquals("Thread: worker", lines[4])
        assertEquals("Fatal: true", lines[5])
        assertEquals("", lines[6])
        assertEquals("java.lang.IllegalStateException: access_token=[REDACTED]", lines[7])
        assertTrue(lines[8].trimStart().startsWith("at tv.telvy.core.crash.LocalCrashLogWriterTest"))
    }

    /** AC-12: after 25 writes at most maxFiles remain, and they are the newest. */
    @Test
    fun ac12RotationKeepsNewestMaxFiles() {
        val writer = writer()
        val written = (1..25).map {
            clock.advanceBy(1.seconds)
            writer.write(Thread.currentThread(), RuntimeException("n$it"), fatal = false)!!
        }
        assertEquals(written.takeLast(20).toSet(), crashFiles().toSet())
    }

    /** AC-12: the total size stays within maxTotalBytes; only crash log files are ever deleted. */
    @Test
    fun ac12RotationRespectsTotalSizeAndSparesOtherFiles() {
        dir.createDirectories()
        val others = listOf("notes.txt", "crash-old.txt", "crash-notes.log", ".crash-1.tmp").map {
            dir.resolve(it).apply { writeText("keep me ".repeat(1000)) }
        }
        val writer = writer(maxTotalBytes = 6_000)
        repeat(25) {
            clock.advanceBy(1.seconds)
            writer.write(Thread.currentThread(), RuntimeException("n$it"), fatal = false)
        }
        assertTrue(crashFiles().filter { CrashLogDirectory.FileName.matches(it.name) }.sumOf { it.fileSize() } <= 6_000)
        assertTrue(crashFiles().isNotEmpty())
        others.forEach { assertTrue(Files.exists(it), it.name) }
    }

    /** AC-12/AC-13 (review): stale `.crash-*.tmp` leftovers are removed on rotation; fresh ones and others stay. */
    @Test
    fun ac13StaleTempFilesAreCleanedUp() {
        dir.createDirectories()
        val stale = dir.resolve(".crash-123.tmp").apply { writeText("partial") }
        Files.setLastModifiedTime(stale, FileTime.from(java.time.Instant.now().minusSeconds(3_600)))
        val fresh = dir.resolve(".crash-456.tmp").apply { writeText("in progress") }
        val other = dir.resolve(".crash-notes.tmp").apply { writeText("x") }
        Files.setLastModifiedTime(other, FileTime.from(java.time.Instant.now().minusSeconds(3_600)))

        writer().write(Thread.currentThread(), RuntimeException("x"), fatal = true)

        assertFalse(Files.exists(stale))
        assertTrue(Files.exists(fresh) && Files.exists(other))
    }

    /** AC-12: an oversized trace is cut to maxFileBytes and ends with …[truncated]. */
    @Test
    fun ac12OversizedTraceIsTruncated() {
        fun recurse(n: Int): Nothing = if (n == 0) error("deep") else recurse(n - 1)
        val deep = runCatching { recurse(500) }.exceptionOrNull()!!
        val path = writer(maxFileBytes = 2_048).write(Thread.currentThread(), deep, fatal = true)!!
        assertTrue(path.fileSize() <= 2_048)
        assertTrue(path.readText().endsWith("…[truncated]"))
    }

    /** AC-13: on POSIX the directory is 0700 and files 0600. */
    @Test
    fun ac13OwnerOnlyPermissions() {
        if (!posix) return
        val path = writer().write(Thread.currentThread(), RuntimeException("x"), fatal = true)!!
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir)))
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(path)))
    }

    /** AC-13: a failure mid-way leaves no partial crash-*.log (and no temp file); write returns null. */
    @Test
    fun ac13FailedWriteLeavesNothing() {
        val writer = writer().apply { beforeCommit = { error("disk full") } }
        assertNull(writer.write(Thread.currentThread(), RuntimeException("x"), fatal = true))
        assertEquals(emptyList(), dir.listDirectoryEntries())
    }

    /** AC-13: a read-only directory makes write return null without throwing. */
    @Test
    fun ac13ReadOnlyDirectoryReturnsNull() {
        if (!posix) return
        dir.createDirectories()
        // The writer's own directory would be re-chmodded to 0700, so its parent is the read-only one.
        val readOnlyWriter = LocalCrashLogWriter(dir.resolve("sub"), "1", clock)
        Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("r-x------"))
        assertNull(readOnlyWriter.write(Thread.currentThread(), RuntimeException("x"), fatal = true))
        assertFalse(Files.exists(dir.resolve("sub")))
    }
}
