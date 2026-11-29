package tv.telvy.data.updater

import android.app.Application
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** AC-17 (Android part) and AC-21: the PackageInstaller gateway against Robolectric's shadows. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AndroidPackageInstallerGatewayTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val installer: PackageInstaller = app.packageManager.packageInstaller
    private val dir: Path = Files.createTempDirectory("gateway-test").toOkioPath()
    private val apk: Path = dir / "update-1.3.0.apk"
    private val artifact = apkArtifact()

    init {
        FileSystem.SYSTEM.write(apk) { write(ApkBody) }
    }

    @AfterTest
    fun cleanUp() {
        FileSystem.SYSTEM.deleteRecursively(dir)
    }

    private fun statusIntent(sessionId: Int, status: Int, confirmation: Intent? = null) = Intent()
        .putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId)
        .putExtra(PackageInstaller.EXTRA_STATUS, status)
        .apply { confirmation?.let { putExtra(Intent.EXTRA_INTENT, it) } }

    private fun deliver(intent: Intent) = InstallStatusReceiver().onReceive(app, intent)

    /** Starts install() and runs it until it waits for the status broadcast; returns (session id, pending result). */
    private fun TestScope.startInstall(file: Path = apk) = run {
        val gateway = AndroidPackageInstallerGateway(app, StandardTestDispatcher(testScheduler))
        val result = async { gateway.install(file, artifact.sha256, artifact) }
        runCurrent()
        installer.allSessions.single().sessionId to result
    }

    @Test
    fun ac21SessionIsAFullInstallForThePackageWithoutDowngrade() {
        val params = AndroidPackageInstallerGateway.sessionParams(artifact)
        assertEquals(PackageInstaller.SessionParams.MODE_FULL_INSTALL, ReflectionHelpers.getField<Int>(params, "mode"))
        assertEquals("tv.telvy", ReflectionHelpers.getField<String>(params, "appPackageName"))
        assertEquals(artifact.size, ReflectionHelpers.getField<Long>(params, "sizeBytes"))
        val flags = ReflectionHelpers.getField<Int>(params, "installFlags")
        listOf("INSTALL_ALLOW_DOWNGRADE", "INSTALL_REQUEST_DOWNGRADE").forEach { name ->
            val flag = ReflectionHelpers.getStaticField<Int>(PackageManager::class.java, name)
            assertEquals(0, flags and flag, "$name must never be requested")
        }
    }

    @Test
    fun ac21CommitTargetsTheExplicitReceiverAndWaitsForConfirmation() = runTest {
        val (sessionId, result) = startInstall()
        assertEquals("tv.telvy", installer.getSessionInfo(sessionId)?.appPackageName)

        val receiver = Intent().setComponent(ComponentName(app, InstallStatusReceiver::class.java))
        val noCreate = PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_MUTABLE
        val commit = assertNotNull(PendingIntent.getBroadcast(app, sessionId, receiver, noCreate))
        assertTrue(shadowOf(commit).isBroadcast)
        assertEquals(ComponentName(app, InstallStatusReceiver::class.java), shadowOf(commit).savedIntent.component)
        assertTrue(shadowOf(commit).flags and PendingIntent.FLAG_MUTABLE != 0)

        val confirmation = Intent("android.content.pm.action.CONFIRM_INSTALL")
        deliver(statusIntent(sessionId, PackageInstaller.STATUS_PENDING_USER_ACTION, confirmation))
        runCurrent()
        val started = assertNotNull(shadowOf(app).nextStartedActivity)
        assertEquals("android.content.pm.action.CONFIRM_INSTALL", started.action)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertFalse(result.isCompleted)

        deliver(statusIntent(sessionId, PackageInstaller.STATUS_SUCCESS))
        runCurrent()
        assertEquals(AppResult.Success(Unit), result.await())
    }

    @Test
    fun ac21ForeignSessionIdIsIgnored() = runTest {
        val (sessionId, result) = startInstall()
        deliver(statusIntent(sessionId + 1, PackageInstaller.STATUS_SUCCESS))
        deliver(statusIntent(sessionId + 1, PackageInstaller.STATUS_PENDING_USER_ACTION, Intent("evil.ACTION")))
        // No session id at all (e.g. a malformed broadcast).
        deliver(Intent().putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS))
        runCurrent()
        assertFalse(result.isCompleted)
        assertNull(shadowOf(app).nextStartedActivity)

        deliver(statusIntent(sessionId, PackageInstaller.STATUS_FAILURE_ABORTED))
        runCurrent()
        assertIs<AppResult.Failure>(result.await())
    }

    @Test
    fun ac21FailureStatusesMapToInstallFailed() = runTest {
        val failures = listOf(
            PackageInstaller.STATUS_FAILURE,
            PackageInstaller.STATUS_FAILURE_ABORTED,
            PackageInstaller.STATUS_FAILURE_BLOCKED,
            PackageInstaller.STATUS_FAILURE_CONFLICT,
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
            PackageInstaller.STATUS_FAILURE_INVALID,
            PackageInstaller.STATUS_FAILURE_STORAGE,
        )
        failures.forEach { status ->
            installer.allSessions.forEach { installer.abandonSession(it.sessionId) }
            val (sessionId, result) = startInstall()
            deliver(statusIntent(sessionId, status))
            runCurrent()
            val failure = assertIs<AppResult.Failure>(result.await())
            assertEquals(UpdateError.InstallFailed, failure.error.toUpdateError(), "status $status")
        }
    }

    @Test
    fun ac17ModifiedFileAbandonsTheSession() = runTest {
        FileSystem.SYSTEM.write(apk) { write(ByteArray(ApkBody.size)) }
        val gateway = AndroidPackageInstallerGateway(app, StandardTestDispatcher(testScheduler))
        val result = gateway.install(apk, artifact.sha256, artifact)
        assertEquals(AppResult.Failure(AppError.Security("HashMismatch")), result)
        assertEquals(UpdateError.HashMismatch, (result as AppResult.Failure).error.toUpdateError())
        assertTrue(installer.allSessions.isEmpty(), "session must be abandoned")
    }
}
