package tv.telvy.core.crash

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class CrashKeyTest {
    /** AC-4: values pass only if they match VALUE_PATTERN after sanitization and are in the key's closed set. */
    @Test
    fun ac4OnlyAllowListedValuesAreAccepted() {
        assertEquals("Full", CrashKey.Distribution.accept("Full"))
        assertEquals("Tv", CrashKey.DeviceType.accept("Tv"))
        assertEquals("Search", CrashKey.TopLevelScreen.accept("Search"))
        assertEquals("media3", CrashKey.PlayerEngine.accept("media3"))
        // Pattern-valid but not a TopLevelDestination name: dropped (screen values are restricted to the enum).
        assertNull(CrashKey.TopLevelScreen.accept("VideoDetails"))
        assertNull(CrashKey.TopLevelScreen.accept("dQw4w9WgXcQ"))
        assertNull(CrashKey.Distribution.accept("Desktop "))
        assertNull(CrashKey.PlayerEngine.accept("a".repeat(40)))
        assertNull(CrashKey.Distribution.accept("user@example.com"))
        assertNull(CrashKey.TopLevelScreen.accept("access_token=abc"))
        assertNull(CrashKey.TopLevelScreen.accept(""))
    }

    /** AC-4: every allowed value itself satisfies VALUE_PATTERN; wire names are fixed. */
    @Test
    fun ac4AllowedValuesMatchPattern() {
        CrashKey.entries.flatMap { it.allowedValues }.forEach { assert(CrashKey.VALUE_PATTERN.matches(it)) { it } }
        assertEquals(
            listOf("distribution", "device_type", "screen", "player_engine"),
            CrashKey.entries.map { it.wireName },
        )
    }

    /** AC-10 (core part): the foss no-ops report nothing and expose capability None. */
    @Test
    fun ac10NoCrashReportingIsInert() = runTest {
        assertEquals(CrashReportingCapability.None, NoCrashReporting.capability)
        NoCrashReporting.setEnabled(true)
        assertFalse(NoCrashReporting.enabled.first())
        assertNull(NoCrashReporting.localLogs)
        NoOpCrashReporter.recordNonFatal(IllegalStateException("x"))
        NoOpCrashReporter.setKey(CrashKey.Distribution, "Foss")
    }
}
