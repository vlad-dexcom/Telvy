package tv.telvy.feature.settings

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import tv.telvy.core.common.Log
import java.awt.EventQueue
import java.awt.FileDialog
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.HeadlessException
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.time.LocalDate
import kotlin.coroutines.resume

/** Asks the user for a file; null when cancelled. */
internal fun interface FileChooser {
    suspend fun choose(save: Boolean, suggestedName: String): Path?
}

/**
 * Desktop [BackupFileGateway] (§3.7): native `java.awt.FileDialog`; writes go to a temp file in the target directory
 * (owner-only on POSIX) that is atomically moved into place; reads refuse symlinks and anything but a regular file.
 * Paths never reach logs.
 */
public class DesktopBackupFileGateway internal constructor(
    private val chooser: FileChooser,
    private val io: CoroutineDispatcher,
    private val today: () -> LocalDate,
    override val available: Boolean,
) : BackupFileGateway {
    @Suppress("InjectDispatcher") // Fixed public constructor; tests use the internal one.
    public constructor() : this(AwtFileChooser, Dispatchers.IO, LocalDate::now, !GraphicsEnvironment.isHeadless())

    override suspend fun save(bytes: ByteArray): FileResult? {
        val target = chooser.choose(save = true, suggestedName = "telvy-settings-${today()}$EXTENSION") ?: return null
        val path = withExtension(target)
        return withContext(io) {
            // The user confirmed overwriting `target`, not a different file with the extension added.
            if (path != target && Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                Log.w(Tag) { "write refused: unconfirmed overwrite" }
                FileResult.Failed
            } else {
                write(path, bytes)
            }
        }
    }

    override suspend fun open(maxBytes: Int): FileResult? {
        val source = chooser.choose(save = false, suggestedName = "") ?: return null
        return withContext(io) { read(source, maxBytes) }
    }

    @Suppress("RedundantSuspendModifier") // Checks for cancellation before the final move.
    private suspend fun write(target: Path, bytes: ByteArray): FileResult {
        val directory = target.toAbsolutePath().parent ?: return FileResult.Failed
        var temp: Path? = null
        return try {
            temp = createOwnerOnlyTemp(directory)
            Files.write(temp, bytes)
            currentCoroutineContext().ensureActive()
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            temp = null
            FileResult.Written
        } catch (e: IOException) {
            Log.w(Tag) { "write failed: ${e::class.simpleName}" }
            FileResult.Failed
        } catch (e: SecurityException) {
            Log.w(Tag) { "write failed: ${e::class.simpleName}" }
            FileResult.Failed
        } catch (e: UnsupportedOperationException) {
            Log.w(Tag) { "write failed: ${e::class.simpleName}" }
            FileResult.Failed
        } finally {
            // Best effort: an incomplete export never stays behind (AC-34).
            temp?.let { runCatching { Files.deleteIfExists(it) } }
        }
    }

    @Suppress("ReturnCount")
    private fun read(source: Path, maxBytes: Int): FileResult = try {
        val attributes = Files.readAttributes(source, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        if (!attributes.isRegularFile) {
            Log.w(Tag) { "read refused: not a regular file" }
            FileResult.Failed
        } else {
            Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS).use { FileResult.Read(it.readNBytes(maxBytes + 1)) }
        }
    } catch (e: IOException) {
        Log.w(Tag) { "read failed: ${e::class.simpleName}" }
        FileResult.Failed
    } catch (e: SecurityException) {
        Log.w(Tag) { "read failed: ${e::class.simpleName}" }
        FileResult.Failed
    }

    private fun createOwnerOnlyTemp(directory: Path): Path =
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            val ownerOnly = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
            Files.createTempFile(directory, TEMP_PREFIX, TEMP_SUFFIX, ownerOnly)
        } else {
            Files.createTempFile(directory, TEMP_PREFIX, TEMP_SUFFIX)
        }

    private fun withExtension(path: Path): Path {
        val name = path.fileName?.toString() ?: return path
        return if (name.endsWith(EXTENSION)) path else path.resolveSibling(name + EXTENSION)
    }

    internal companion object {
        const val EXTENSION: String = ".telvy-settings"
        private const val TEMP_PREFIX = ".telvy-settings-"
        private const val TEMP_SUFFIX = ".tmp"
        private const val Tag = "SettingsFiles"
    }
}

/** Native file dialog on the AWT event thread (modal; it pumps events while open). */
private object AwtFileChooser : FileChooser {
    override suspend fun choose(save: Boolean, suggestedName: String): Path? = suspendCancellableCoroutine { cont ->
        EventQueue.invokeLater {
            val path = try {
                val dialog = FileDialog(null as Frame?, "", if (save) FileDialog.SAVE else FileDialog.LOAD)
                if (save) dialog.file = suggestedName
                dialog.setFilenameFilter { _, name -> name.endsWith(DesktopBackupFileGateway.EXTENSION) }
                dialog.isVisible = true
                val directory = dialog.directory
                val file = dialog.file
                dialog.dispose()
                if (directory != null && file != null) Path.of(directory, file) else null
            } catch (e: HeadlessException) {
                Log.w("SettingsFiles") { "no file dialog: ${e::class.simpleName}" }
                null
            }
            if (cont.isActive) cont.resume(path)
        }
    }
}
