package tv.telvy

import android.app.Application
import android.content.pm.PackageManager
import org.junit.runner.RunWith
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import tv.telvy.data.updater.UpdateService
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertSame

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class UpdaterFlavorTest {
    /** updater AC-28: the foss flavor module binds UpdateService.Disabled. */
    @Test
    fun ac28FossBindsDisabledUpdater() {
        val koin = koinApplication {
            modules(flavorModule, module { single { BuildInfo(versionName = "9.9", isDebug = true) } })
        }.koin
        assertSame(UpdateService.Disabled, koin.get<UpdateService>())
    }

    /** updater AC-29: the foss merged manifest has neither REQUEST_INSTALL_PACKAGES nor InstallStatusReceiver. */
    @Test
    fun ac29FossManifestHasNoInstaller() {
        val context = RuntimeEnvironment.getApplication()
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_RECEIVERS,
        )
        assertFalse(info.requestedPermissions.orEmpty().contains("android.permission.REQUEST_INSTALL_PACKAGES"))
        assertFalse(info.receivers.orEmpty().any { it.name.endsWith("InstallStatusReceiver") })
    }
}
