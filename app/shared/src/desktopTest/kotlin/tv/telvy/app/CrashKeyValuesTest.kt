package tv.telvy.app

import tv.telvy.core.crash.CrashKey
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.navigation.TopLevelDestination
import kotlin.test.Test
import kotlin.test.assertEquals

/** crash-reporting AC-4: CrashKey value sets mirror the app enums (core:crash cannot depend on them). */
class CrashKeyValuesTest {
    @Test
    fun ac4CrashKeyValuesMatchAppEnums() {
        assertEquals(TopLevelDestination.entries.map { it.name }.toSet(), CrashKey.TopLevelScreen.allowedValues)
        assertEquals(Distribution.entries.map { it.name }.toSet(), CrashKey.Distribution.allowedValues)
        assertEquals(DeviceType.entries.map { it.name }.toSet(), CrashKey.DeviceType.allowedValues)
    }
}
