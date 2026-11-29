package tv.telvy.data.updater

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.HashingSink
import okio.Path
import okio.buffer
import okio.sink
import okio.use
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import java.io.IOException

/**
 * V7 on Android (updater spec §3.2): a `MODE_FULL_INSTALL` PackageInstaller session (never a downgrade request), the
 * APK re-hashed while streamed into the session (TOCTOU, AC-17), committed to the explicit [InstallStatusReceiver].
 */
internal class AndroidPackageInstallerGateway(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
) : PackageInstallerGateway {

    override fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    override fun openInstallPermissionSettings(): Boolean {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            // Some TV boxes / Fire TV have no such screen; the UI shows text instructions.
            false
        }
    }

    override suspend fun install(file: Path, sha256: String, artifact: UpdateManifest.Artifact): AppResult<Unit> {
        val installer = context.packageManager.packageInstaller
        val sessionId = withContext(ioDispatcher) { installer.createSessionOrNull(artifact) }
            ?: return failure(AppError.Storage("Cannot create install session"))
        val statuses = InstallStatusBus.register(sessionId)
        var committed = false
        try {
            val error = withContext(ioDispatcher) { writeAndCommit(installer, sessionId, file, sha256, artifact.size) }
            committed = error == null
            return if (error == null) awaitResult(statuses) else failure(error)
        } finally {
            // Hash mismatch, write error or cancellation before the commit: nothing may stay staged (AC-17).
            if (!committed) installer.abandonQuietly(sessionId)
            InstallStatusBus.unregister(sessionId)
        }
    }

    private fun PackageInstaller.createSessionOrNull(artifact: UpdateManifest.Artifact): Int? = try {
        createSession(sessionParams(artifact))
    } catch (e: IOException) {
        Log.w(Tag) { "Cannot create install session: ${e::class.simpleName}" }
        null
    }

    /** Null once committed; otherwise the error (the caller abandons the session). */
    private fun writeAndCommit(
        installer: PackageInstaller,
        sessionId: Int,
        file: Path,
        sha256: String,
        size: Long,
    ): AppError? = try {
        installer.openSession(sessionId).use { session ->
            if (streamVerified(session, file, size) == sha256) {
                session.commit(statusPendingIntent(context, sessionId).intentSender)
                null
            } else {
                AppError.Security("HashMismatch")
            }
        }
    } catch (e: IOException) {
        AppError.Storage("Cannot write install session", e)
    } catch (e: SecurityException) {
        AppError.Unknown("InstallFailed: session rejected", e)
    }

    /** Copies [file] into the session and returns the lowercase hex SHA-256 of exactly the bytes written. */
    private fun streamVerified(session: PackageInstaller.Session, file: Path, size: Long): String =
        session.openWrite(ApkName, 0, size).use { output ->
            val hashing = HashingSink.sha256(output.sink())
            val buffered = hashing.buffer()
            fileSystem.source(file).use { buffered.writeAll(it) }
            buffered.flush()
            session.fsync(output)
            hashing.hash.hex()
        }

    private suspend fun awaitResult(statuses: ReceiveChannel<InstallStatusBus.Event>): AppResult<Unit> {
        var result: AppResult<Unit>? = null
        while (result == null) {
            val event = statuses.receiveCatching().getOrNull()
            result = when {
                event == null -> failure(AppError.Unknown("InstallFailed: status channel closed"))
                event.status != PackageInstaller.STATUS_PENDING_USER_ACTION -> event.toResult()
                event.confirmation == null -> failure(AppError.Unknown("InstallFailed: no confirmation"))
                else -> {
                    // The system "Do you want to update this app?" dialog; the final status follows.
                    context.startActivity(event.confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    null
                }
            }
        }
        return result
    }

    private fun InstallStatusBus.Event.toResult(): AppResult<Unit> =
        if (status == PackageInstaller.STATUS_SUCCESS) {
            AppResult.Success(Unit)
        } else {
            failure(AppError.Unknown("InstallFailed: status $status"))
        }

    private fun PackageInstaller.abandonQuietly(sessionId: Int) {
        try {
            abandonSession(sessionId)
        } catch (_: SecurityException) {
            // Already abandoned or finished.
        }
    }

    private fun failure(error: AppError): AppResult.Failure {
        Log.w(Tag) { "Install failed: ${error::class.simpleName}" }
        return AppResult.Failure(error)
    }

    internal companion object {
        private const val ApkName = "base.apk"
        private const val Tag = "Updater"

        fun sessionParams(artifact: UpdateManifest.Artifact): PackageInstaller.SessionParams =
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(artifact.packageName)
                setSize(artifact.size)
            }

        /** Explicit broadcast to the non-exported receiver; mutable on API 31+ so the installer can add its extras. */
        fun statusPendingIntent(context: Context, sessionId: Int): PendingIntent {
            val intent = Intent().setComponent(ComponentName(context, InstallStatusReceiver::class.java))
            val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            return PendingIntent.getBroadcast(context, sessionId, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable)
        }
    }
}
