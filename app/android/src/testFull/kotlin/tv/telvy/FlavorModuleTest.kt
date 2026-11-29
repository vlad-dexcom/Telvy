package tv.telvy

import android.app.Application
import org.junit.runner.RunWith
import org.koin.core.context.stopKoin
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import tv.telvy.app.AppInfo
import tv.telvy.app.Distribution
import tv.telvy.core.crash.CrashReporter
import tv.telvy.core.crash.CrashReporting
import tv.telvy.core.crash.CrashReportingCapability
import tv.telvy.crash.firebaseCrashlyticsFacade
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class FlavorModuleTest {
    /** AC-14: the `full` flavor module binds Distribution.Full. */
    @Test
    fun ac14FlavorBindsFull() {
        val koin = koinApplication {
            modules(flavorModule, module { single { BuildInfo(versionName = "9.9", isDebug = true) } })
        }.koin
        assertEquals(AppInfo("9.9", Distribution.Full, isDebug = true), koin.get<AppInfo>())
    }
}

/** crash-reporting AC-8: the default prePr build has no google-services.json, so Firebase is not initialized. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FullWithoutFirebaseTest {
    @AfterTest
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun ac8NoFirebaseMeansUnavailableAndStartupDoesNotThrow() {
        val context = RuntimeEnvironment.getApplication()
        assertNull(firebaseCrashlyticsFacade(context))

        val koin = startTelvy(context, flavorModule)
        val crash = koin.get<CrashReporting>()
        assertEquals(CrashReportingCapability.Unavailable, crash.capability)
        assertSame<Any>(crash, koin.get<CrashReporter>())
    }
}
