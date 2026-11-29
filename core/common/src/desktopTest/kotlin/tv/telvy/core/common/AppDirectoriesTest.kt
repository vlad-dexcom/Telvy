package tv.telvy.core.common

import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals

class AppDirectoriesTest {
    private val home = "/home/u"

    @Test
    fun ac35_macOsUsesApplicationSupport() {
        assertEquals(
            Paths.get(home, "Library", "Application Support", "Telvy"),
            resolveDataDir("Mac OS X", home) { null },
        )
    }

    @Test
    fun ac35_windowsUsesAppData() {
        assertEquals(Paths.get("R:/AppData", "Telvy"), resolveDataDir("Windows 11", home) { "R:/AppData" })
        assertEquals(Paths.get(home, "AppData", "Roaming", "Telvy"), resolveDataDir("Windows 11", home) { null })
    }

    @Test
    fun ac35_linuxUsesXdgConfigHomeOrDotConfig() {
        assertEquals(Paths.get("/xdg", "telvy"), resolveDataDir("Linux", home) { "/xdg" })
        assertEquals(Paths.get(home, ".config", "telvy"), resolveDataDir("Linux", home) { null })
        // Relative XDG_CONFIG_HOME is invalid per the XDG spec and is ignored.
        assertEquals(Paths.get(home, ".config", "telvy"), resolveDataDir("Linux", home) { "relative" })
    }

    @Test
    fun ac35_dataDirIsAbsoluteForCurrentOs() {
        assert(AppDirectories.dataDir.isAbsolute)
    }
}
