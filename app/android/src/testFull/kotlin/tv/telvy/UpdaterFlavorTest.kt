package tv.telvy

import android.app.Application
import android.content.pm.PackageManager
import org.junit.runner.RunWith
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.koinApplication
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import tv.telvy.app.appModules
import tv.telvy.data.updater.DefaultUpdateService
import tv.telvy.data.updater.UpdateService
import tv.telvy.data.updater.UpdateState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class UpdaterFlavorTest {
    /** updater AC-30: the full flavor binds the real updater, configured with the embedded release key (packaging §3.5). */
    @Test
    fun ac30FullBindsDefaultUpdateService() {
        val koin = koinApplication {
            androidContext(RuntimeEnvironment.getApplication())
            modules(appModules(flavorModule))
        }.koin
        try {
            val service = koin.get<UpdateService>()
            assertIs<DefaultUpdateService>(service)
            assertEquals(UpdateState.Idle, service.state.value)
        } finally {
            koin.close()
        }
    }

    /** updater AC-29: full merged manifest has REQUEST_INSTALL_PACKAGES and a non-exported InstallStatusReceiver. */
    @Test
    fun ac29FullManifestHasInstaller() {
        val context = RuntimeEnvironment.getApplication()
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_RECEIVERS,
        )
        assertTrue(info.requestedPermissions.orEmpty().contains("android.permission.REQUEST_INSTALL_PACKAGES"))
        val receiver = info.receivers.orEmpty().single { it.name == "tv.telvy.data.updater.InstallStatusReceiver" }
        assertFalse(receiver.exported)
        assertEquals("tv.telvy", context.packageName)
    }
}
