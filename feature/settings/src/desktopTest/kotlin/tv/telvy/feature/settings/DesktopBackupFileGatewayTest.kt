package tv.telvy.feature.settings

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.LocalDate
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Suppress("InjectDispatcher") // Unconfined: file I/O runs inline in these tests.
class DesktopBackupFileGatewayTest {
    private val dir: Path = Files.createTempDirectory("settings-gateway")
    private var chosen: Path? = null
    private val suggested = mutableListOf<String>()

    private val gateway = DesktopBackupFileGateway(
        chooser = { _, name ->
            suggested += name
            chosen
        },
        io = Dispatchers.Unconfined,
        today = { LocalDate.of(2026, 11, 29) },
        available = true,
    )

    @AfterTest
    fun cleanUp() {
        dir.toFile().deleteRecursively()
    }

    /** AC-37: written through a temp file and an atomic move; owner-only on POSIX; nothing else left behind. */
    @Test
    fun ac37WritesAtomicallyOwnerOnly() = runTest {
        chosen = dir.resolve("backup")
        assertEquals(FileResult.Written, gateway.save("payload".encodeToByteArray()))
        val written = dir.resolve("backup.telvy-settings")
        assertContentEquals("payload".encodeToByteArray(), Files.readAllBytes(written))
        assertEquals(listOf("telvy-settings-2026-11-29.telvy-settings"), suggested)
        assertEquals(listOf(written), Files.list(dir).use { it.toList() })
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(written)))
        }
        // Overwriting the file the user chose replaces it in one move.
        chosen = written
        assertEquals(FileResult.Written, gateway.save("second".encodeToByteArray()))
        assertContentEquals("second".encodeToByteArray(), Files.readAllBytes(written))
        assertEquals(1, Files.list(dir).use { it.count() })
    }

    /** AC-37: adding the extension never overwrites a file the user did not confirm. */
    @Test
    fun ac37ExtensionNeverOverwritesAnUnconfirmedFile() = runTest {
        val existing = Files.writeString(dir.resolve("backup.telvy-settings"), "keep")
        chosen = dir.resolve("backup")
        assertEquals(FileResult.Failed, gateway.save("new".encodeToByteArray()))
        assertEquals("keep", Files.readString(existing))
        assertEquals(listOf(existing), Files.list(dir).use { it.toList() })
    }

    /** AC-37: a failed write reports Failed and leaves no temp file (AC-34: incomplete files are deleted). */
    @Test
    fun ac37FailedWriteLeavesNothing() = runTest {
        val occupied = Files.createDirectory(dir.resolve("taken.telvy-settings"))
        Files.writeString(occupied.resolve("child"), "x")
        chosen = occupied
        assertEquals(FileResult.Failed, gateway.save("payload".encodeToByteArray()))
        assertEquals(listOf(occupied), Files.list(dir).use { it.toList() })
        chosen = dir.resolve("missing-dir/backup.telvy-settings")
        assertEquals(FileResult.Failed, gateway.save("payload".encodeToByteArray()))
    }

    /** AC-37: a symlink or a directory chosen for import is refused; a regular file is read. */
    @Test
    fun ac37RefusesSymlinksAndDirectories() = runTest {
        val real = Files.write(dir.resolve("real.telvy-settings"), "content".encodeToByteArray())
        chosen = real
        assertContentEquals("content".encodeToByteArray(), assertIs<FileResult.Read>(gateway.open(1024)).bytes)
        chosen = Files.createSymbolicLink(dir.resolve("link.telvy-settings"), real)
        assertEquals(FileResult.Failed, gateway.open(1024))
        chosen = dir
        assertEquals(FileResult.Failed, gateway.open(1024))
        chosen = dir.resolve("absent")
        assertEquals(FileResult.Failed, gateway.open(1024))
    }

    /** AC-30: the gateway reads at most maxBytes + 1 bytes. */
    @Test
    fun ac30ReadsAtMostMaxPlusOne() = runTest {
        chosen = Files.write(dir.resolve("big"), ByteArray(10_000))
        assertEquals(101, assertIs<FileResult.Read>(gateway.open(100)).bytes.size)
    }

    /** Cancelled pickers return null. */
    @Test
    fun cancelledPickerReturnsNull() = runTest {
        chosen = null
        assertNull(gateway.save(ByteArray(1)))
        assertNull(gateway.open(10))
        assertTrue(Files.list(dir).use { it.count() } == 0L)
    }
}
