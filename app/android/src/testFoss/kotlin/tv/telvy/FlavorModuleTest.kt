package tv.telvy

import org.koin.dsl.koinApplication
import org.koin.dsl.module
import tv.telvy.app.AppInfo
import tv.telvy.app.Distribution
import kotlin.test.Test
import kotlin.test.assertEquals

class FlavorModuleTest {
    /** AC-14: the `foss` flavor module binds Distribution.Foss. */
    @Test
    fun ac14FlavorBindsFoss() {
        val koin = koinApplication {
            modules(flavorModule, module { single { BuildInfo(versionName = "9.9", isDebug = true) } })
        }.koin
        assertEquals(AppInfo("9.9", Distribution.Foss, isDebug = true), koin.get<AppInfo>())
    }
}
