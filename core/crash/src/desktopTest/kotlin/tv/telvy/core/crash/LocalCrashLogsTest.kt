package tv.telvy.core.crash

import kotlinx.coroutines.runBlocking
import tv.telvy.core.testing.FakeClock
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class LocalCrashLogsTest {
    private val root: Path = Files.createTempDirectory("telvy-crash")
    private val dir: Path = root.resolve("crashes")

    @AfterTest
    fun tearDown() {
        root.toFile().deleteRecursively()
    }

    /** AC-15: list() is newest first; clear() deletes crash logs only. */
    @Test
    fun ac15ListNewestFirstAndClearOnlyCrashLogs() = runBlocking {
        val clock = FakeClock(Instant.parse("2026-01-01T00:00:00Z"))
        val writer = LocalCrashLogWriter(dir, "1", clock)
        val written = (1..3).map {
            clock.advanceBy(1.minutes)
            writer.write(Thread.currentThread(), RuntimeException("$it"), fatal = true)!!
        }
        val other = dir.resolve("notes.txt").apply { writeText("x") }
        val logs = FileCrashLogs(dir, FolderOpener { true })

        val listed = logs.list()
        assertEquals(written.reversed(), listed.map { it.path })
        assertEquals(Instant.parse("2026-01-01T00:03:00Z"), listed.first().createdAt)
        assertEquals(written.last().fileSize(), listed.first().sizeBytes)

        logs.clear()
        assertEquals(emptyList(), logs.list())
        assertTrue(other.exists())
    }

    /** AC-15: openFolder() creates the directory and calls the opener. */
    @Test
    fun ac15OpenFolderCreatesDirectoryAndCallsOpener() = runBlocking {
        val opened = mutableListOf<Path>()
        val logs = FileCrashLogs(dir, FolderOpener { opened.add(it) })
        assertFalse(dir.exists())
        assertTrue(logs.openFolder())
        assertTrue(Files.isDirectory(dir))
        assertEquals(listOf(dir), opened)
        assertEquals(emptyList(), FileCrashLogs(root.resolve("none"), FolderOpener { true }).list())
    }

    /** AC-15: openFolder() returns false when java.awt.Desktop OPEN is unsupported (seam) or the opener fails. */
    @Test
    fun ac15OpenFolderUnsupportedReturnsFalse() = runBlocking {
        var openCalls = 0
        val unsupported = AwtFolderOpener(openSupported = { false }, open = { openCalls++ })
        assertFalse(FileCrashLogs(dir, unsupported).openFolder())
        assertEquals(0, openCalls)

        val failing = AwtFolderOpener(openSupported = { true }, open = { error("no file manager") })
        assertFalse(FileCrashLogs(dir, failing).openFolder())

        dir.createDirectories()
        assertTrue(FileCrashLogs(dir, AwtFolderOpener(openSupported = { true }, open = { openCalls++ })).openFolder())
        assertEquals(1, openCalls)
    }
}
