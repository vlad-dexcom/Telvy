package tv.telvy

import org.koin.dsl.koinApplication
import org.koin.dsl.module
import tv.telvy.app.AppInfo
import tv.telvy.app.Distribution
import kotlin.test.Test
import kotlin.test.assertEquals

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
