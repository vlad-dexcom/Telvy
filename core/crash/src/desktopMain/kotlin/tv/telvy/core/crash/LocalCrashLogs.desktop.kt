package tv.telvy.core.crash

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.io.File
import java.nio.file.Path
import kotlin.time.Instant

public actual interface LocalCrashLogs {
    /** AppDirectories.logDir/crashes; may not exist yet. */
    public val directory: Path

    /** Newest first. */
    public suspend fun list(): List<CrashLogFile>

    /** Creates the directory (0700) if needed and opens it in the OS file manager; false if unsupported/failed. */
    public suspend fun openFolder(): Boolean

    /** Deletes every crash log file in [directory] (and nothing else). */
    public suspend fun clear()
}

public data class CrashLogFile(val path: Path, val createdAt: Instant, val sizeBytes: Long)

/** Opens a directory in the OS file manager; returns false if that is unsupported or fails. */
internal fun interface FolderOpener {
    fun open(directory: Path): Boolean
}

/** [FolderOpener] over `java.awt.Desktop` `OPEN`; the two lambdas are the test seam (AC-15). */
internal class AwtFolderOpener(
    private val openSupported: () -> Boolean = {
        Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)
    },
    private val open: (File) -> Unit = { Desktop.getDesktop().open(it) },
) : FolderOpener {
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    override fun open(directory: Path): Boolean = try {
        if (openSupported()) {
            open(directory.toFile())
            true
        } else {
            false
        }
    } catch (e: Exception) {
        false
    }
}

/** [LocalCrashLogs] over the files [CrashLogDirectory] manages. */
internal class FileCrashLogs(
    override val directory: Path,
    private val opener: FolderOpener = AwtFolderOpener(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : LocalCrashLogs {
    override suspend fun list(): List<CrashLogFile> = withContext(ioDispatcher) {
        CrashLogDirectory.list(directory)
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    override suspend fun openFolder(): Boolean = withContext(ioDispatcher) {
        try {
            CrashLogDirectory.create(directory)
            opener.open(directory)
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun clear() {
        withContext(ioDispatcher) {
            CrashLogDirectory.list(directory).forEach { CrashLogDirectory.deleteQuietly(it.path) }
            CrashLogDirectory.deleteStaleTempFiles(directory)
        }
    }
}
