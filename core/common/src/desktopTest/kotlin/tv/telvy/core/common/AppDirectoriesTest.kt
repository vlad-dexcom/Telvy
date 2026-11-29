package tv.telvy.core.common

import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals

class AppDirectoriesTest {
    private val home = "/home/u"

    @Test
    fun ac35MacOsUsesApplicationSupport() {
        assertEquals(
            Paths.get(home, "Library", "Application Support", "Telvy"),
            resolveDataDir("Mac OS X", home) { null },
        )
    }

    @Test
    fun ac35WindowsUsesAppData() {
        assertEquals(Paths.get("R:/AppData", "Telvy"), resolveDataDir("Windows 11", home) { "R:/AppData" })
        assertEquals(Paths.get(home, "AppData", "Roaming", "Telvy"), resolveDataDir("Windows 11", home) { null })
    }

    @Test
    fun ac35LinuxUsesXdgConfigHomeOrDotConfig() {
        assertEquals(Paths.get("/xdg", "telvy"), resolveDataDir("Linux", home) { "/xdg" })
        assertEquals(Paths.get(home, ".config", "telvy"), resolveDataDir("Linux", home) { null })
        // Relative XDG_CONFIG_HOME is invalid per the XDG spec and is ignored.
        assertEquals(Paths.get(home, ".config", "telvy"), resolveDataDir("Linux", home) { "relative" })
    }

    @Test
    fun ac35DataDirIsAbsoluteForCurrentOs() {
        assert(AppDirectories.dataDir.isAbsolute)
    }

    @Test
    fun cacheDirPerOs() {
        assertEquals(Paths.get(home, "Library", "Caches", "Telvy"), resolveCacheDir("Mac OS X", home) { null })
        assertEquals(Paths.get("L:/Local", "Telvy", "Cache"), resolveCacheDir("Windows 11", home) { "L:/Local" })
        assertEquals(
            Paths.get(home, "AppData", "Local", "Telvy", "Cache"),
            resolveCacheDir("Windows 11", home) { null },
        )
        assertEquals(
            Paths.get(home, "AppData", "Local", "Telvy", "Cache"),
            resolveCacheDir("Windows 11", home) { "relative" },
        )
        assertEquals(Paths.get("/xdg-cache", "telvy"), resolveCacheDir("Linux", home) { "/xdg-cache" })
        assertEquals(Paths.get(home, ".cache", "telvy"), resolveCacheDir("Linux", home) { null })
        assertEquals(Paths.get(home, ".cache", "telvy"), resolveCacheDir("Linux", home) { "relative" })
        assert(AppDirectories.cacheDir.isAbsolute)
    }
}

/** crash-reporting AC-16: AppDirectories.logDir per OS, with the XDG/LOCALAPPDATA fallbacks; never created. */
class AppDirectoriesLogDirTest {
    private val home = "/home/u"

    @Test
    fun crashAc16MacOsUsesLibraryLogs() {
        assertEquals(Paths.get(home, "Library", "Logs", "Telvy"), resolveLogDir("Mac OS X", home) { null })
    }

    @Test
    fun crashAc16WindowsUsesLocalAppDataWithFallback() {
        assertEquals(
            Paths.get("L:/Local", "Telvy", "logs"),
            resolveLogDir("Windows 11", home) { if (it == "LOCALAPPDATA") "L:/Local" else "R:/Roaming" },
        )
        assertEquals(Paths.get(home, "AppData", "Local", "Telvy", "logs"), resolveLogDir("Windows 11", home) { null })
        assertEquals(Paths.get(home, "AppData", "Local", "Telvy", "logs"), resolveLogDir("Windows 11", home) { " " })
        // A relative LOCALAPPDATA is ignored, as for cacheDir.
        assertEquals(Paths.get(home, "AppData", "Local", "Telvy", "logs"), resolveLogDir("Windows 11", home) { "rel" })
    }

    @Test
    fun crashAc16LinuxUsesXdgStateHomeOrLocalState() {
        assertEquals(
            Paths.get("/state", "telvy", "logs"),
            resolveLogDir("Linux", home) { if (it == "XDG_STATE_HOME") "/state" else null },
        )
        assertEquals(Paths.get(home, ".local", "state", "telvy", "logs"), resolveLogDir("Linux", home) { null })
        assertEquals(Paths.get(home, ".local", "state", "telvy", "logs"), resolveLogDir("Linux", home) { "relative" })
    }

    @Test
    fun crashAc16LogDirIsAbsoluteAndNotCreated() {
        val previous = System.getProperty("user.home")
        val fakeHome = java.nio.file.Files.createTempDirectory("telvy-home")
        try {
            System.setProperty("user.home", fakeHome.toString())
            val dir = AppDirectories.logDir
            assert(dir.isAbsolute)
            // XDG_STATE_HOME/LOCALAPPDATA of the real environment may point elsewhere; either way nothing is created.
            assertEquals(false, java.nio.file.Files.exists(dir) && dir.startsWith(fakeHome))
        } finally {
            System.setProperty("user.home", previous)
        }
    }
}
