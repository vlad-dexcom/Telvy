package tv.telvy.core.common

import kotlin.test.Test
import kotlin.test.assertEquals

class PlatformTest {
    @Test
    fun appTitleContainsPlatformName() {
        assertEquals("Telvy (Desktop)", appTitle(Platform.Desktop))
    }
}
