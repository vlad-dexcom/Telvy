package tv.telvy

import org.koin.dsl.koinApplication
import org.koin.dsl.module
import tv.telvy.app.AppInfo
import tv.telvy.app.Distribution
import tv.telvy.core.crash.CrashReporter
import tv.telvy.core.crash.CrashReporting
import tv.telvy.core.crash.CrashReportingCapability
import tv.telvy.core.crash.NoCrashReporting
import tv.telvy.core.crash.NoOpCrashReporter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class FlavorModuleTest {
    /** AC-14: the `foss` flavor module binds Distribution.Foss. */
    @Test
    fun ac14FlavorBindsFoss() {
        val koin = koinApplication {
            modules(flavorModule, module { single { BuildInfo(versionName = "9.9", isDebug = true) } })
        }.koin
        assertEquals(AppInfo("9.9", Distribution.Foss, isDebug = true), koin.get<AppInfo>())
    }

    /** crash-reporting AC-10: foss resolves CrashReporting to NoCrashReporting (capability None). */
    @Test
    fun ac10FossBindsNoCrashReporting() {
        val koin = koinApplication { modules(flavorModule) }.koin
        assertSame<Any>(NoCrashReporting, koin.get<CrashReporting>())
        assertEquals(CrashReportingCapability.None, koin.get<CrashReporting>().capability)
        assertSame<Any>(NoOpCrashReporter, koin.get<CrashReporter>())
    }
}
