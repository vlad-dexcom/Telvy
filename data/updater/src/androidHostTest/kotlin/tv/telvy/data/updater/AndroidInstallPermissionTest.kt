package tv.telvy.data.updater

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** AC-22: "Install unknown apps" permission handling of [AndroidPackageInstallerGateway]. */
@RunWith(RobolectricTestRunner::class)
class AndroidInstallPermissionTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    @Test
    fun ac22CanInstallFollowsCanRequestPackageInstalls() {
        val gateway = AndroidPackageInstallerGateway(app)
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        assertFalse(gateway.canInstall())
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        assertTrue(gateway.canInstall())
    }

    @Test
    fun ac22OpenInstallPermissionSettingsTargetsThisPackage() {
        val telvy = object : ContextWrapper(app) {
            override fun getPackageName(): String = "tv.telvy"
        }
        assertTrue(AndroidPackageInstallerGateway(telvy).openInstallPermissionSettings())
        val started = assertNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, started.action)
        assertEquals("package:tv.telvy", started.dataString)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun ac22MissingSettingsScreenReturnsFalse() {
        val noSettings = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent?): Unit = throw ActivityNotFoundException()
        }
        assertFalse(AndroidPackageInstallerGateway(noSettings).openInstallPermissionSettings())
    }

    @Test
    fun ac22ServiceReportsNeedsInstallPermission() = runTest {
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        val h = UpdaterHarness()
        val service = DefaultUpdateService(
            httpClientProvider = lazyOf(h.client),
            settingsProvider = lazyOf(h.settings),
            installedApp = h.installedApp,
            archiveInspector = h.inspector,
            osSignatureVerifier = NotApplicableOsSignatureVerifier,
            installer = AndroidPackageInstallerGateway(app),
            selector = AndroidArtifactSelector,
            downloadDir = h.downloadDir,
            clock = h.clock,
            dispatchers = TestDispatchers,
            publicKeys = listOf(h.key.publicKey),
            location = ManifestLocation.Production,
            freeSpace = { Long.MAX_VALUE },
            language = { "en" },
        )
        service.check(userInitiated = true)
        service.download()
        assertIs<UpdateState.ReadyToInstall>(service.state.value)
        service.install()
        assertEquals(UpdateState.NeedsInstallPermission, service.state.value)
        assertTrue(app.packageManager.packageInstaller.allSessions.isEmpty())
        FileSystem.SYSTEM.deleteRecursively(h.downloadDir)
    }
}
