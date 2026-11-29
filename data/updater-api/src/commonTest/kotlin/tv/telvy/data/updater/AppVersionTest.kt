package tv.telvy.data.updater

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppVersionTest {
    /** AC-7 / AC-13: only MAJOR.MINOR.PATCH parses; "dev" and other suffixes do not. */
    @Test
    fun ac7ParsesOnlyStrictSemver() {
        assertEquals(AppVersion(1, 2, 3), AppVersion.parse("1.2.3"))
        assertEquals(AppVersion(0, 0, 0), AppVersion.parse("0.0.0"))
        listOf(
            "dev", "", "1.2", "1.2.3.4", "1.2.3-beta", "v1.2.3",
            "01.2.3", " 1.2.3", "1.2.3\n", "1.-2.3", "9999999999.0.0",
        ).forEach { assertNull(AppVersion.parse(it), it) }
    }

    @Test
    fun ac10ComparesNumerically() {
        assertTrue(AppVersion(1, 10, 0) > AppVersion(1, 9, 9))
        assertTrue(AppVersion(2, 0, 0) > AppVersion(1, 99, 99))
        assertEquals("1.10.0", AppVersion(1, 10, 0).toString())
    }

    /** AC-34: UpdateService.Disabled never leaves NotConfigured. */
    @Test
    fun ac34DisabledStaysNotConfigured() = runTest {
        val service = UpdateService.Disabled
        service.check(userInitiated = true)
        service.download()
        service.install()
        service.skip(AppVersion(1, 0, 0))
        service.cancel()
        assertEquals(UpdateState.NotConfigured, service.state.value)
        assertFalse(service.openInstallPermissionSettings())
    }
}
