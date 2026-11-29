package tv.telvy.data.updater

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.HashingSink
import okio.Path
import okio.blackholeSink
import okio.buffer
import okio.use
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import java.io.IOException

/**
 * Desktop hand-off (§7 decision 7): re-hash the verified file, then start the OS installer with an argv list (absolute
 * executable, file as a separate argument, no shell). The app quits afterwards; Telvy never elevates.
 */
internal class DesktopInstallerGateway(
    private val os: DesktopOs = desktopOs(),
    private val runner: CommandRunner = ProcessCommandRunner,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
    private val systemRoot: String = System.getenv("SystemRoot") ?: WindowsSignatureVerifier.DefaultSystemRoot,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : PackageInstallerGateway {
    override suspend fun install(file: Path, sha256: String, artifact: UpdateManifest.Artifact): AppResult<Unit> =
        withContext(io) {
            val actual = try {
                HashingSink.sha256(blackholeSink()).use { sink ->
                    fileSystem.source(file).buffer().use { it.readAll(sink) }
                    sink.hash.hex()
                }
            } catch (e: IOException) {
                return@withContext AppResult.Failure(AppError.Storage("Update file unreadable", e))
            }
            if (actual != sha256) return@withContext AppResult.Failure(AppError.Security("HashMismatch"))
            val argv = installerArgv(os, file.absoluteString(), systemRoot)
                ?: return@withContext AppResult.Failure(
                    AppError.Unavailable(tv.telvy.core.common.UnavailableReason.Unsupported, "No installer"),
                )
            if (runner.start(argv)) {
                AppResult.Success(Unit)
            } else {
                AppResult.Failure(
                    AppError.Unavailable(tv.telvy.core.common.UnavailableReason.Unsupported, "No installer")
                )
            }
        }

    internal companion object {
        fun installerArgv(os: DesktopOs, path: String, systemRoot: String): List<String>? = when (os) {
            DesktopOs.Windows -> listOf("$systemRoot\\System32\\msiexec.exe", "/i", path)
            DesktopOs.MacOs -> listOf("/usr/bin/open", path)
            DesktopOs.Linux -> listOf("/usr/bin/xdg-open", path)
            DesktopOs.Other -> null
        }
    }
}
