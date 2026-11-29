package tv.telvy.core.common

import java.nio.file.Path
import java.nio.file.Paths

/** Per-OS locations of Telvy's persistent, non-secret data on Desktop. */
public object AppDirectories {
    /**
     * Application data directory (settings, database); not created by this call:
     * macOS `~/Library/Application Support/Telvy`, Windows `%APPDATA%\Telvy`,
     * Linux and others `${XDG_CONFIG_HOME:-~/.config}/telvy`.
     */
    public val dataDir: Path
        get() = resolveDataDir(
            osName = System.getProperty("os.name").orEmpty(),
            userHome = System.getProperty("user.home").orEmpty(),
            env = System::getenv,
        )

    /**
     * Cache directory for disposable data (image cache); not created by this call:
     * macOS `~/Library/Caches/Telvy`, Windows `%LOCALAPPDATA%\Telvy\Cache` (a relative value is ignored),
     * Linux and others `${XDG_CACHE_HOME:-~/.cache}/telvy`.
     */
    public val cacheDir: Path
        get() = resolveCacheDir(
            osName = System.getProperty("os.name").orEmpty(),
            userHome = System.getProperty("user.home").orEmpty(),
            env = System::getenv,
        )
}

internal fun resolveDataDir(osName: String, userHome: String, env: (String) -> String?): Path {
    val os = osName.lowercase()
    return when {
        os.startsWith("mac") || os.startsWith("darwin") ->
            Paths.get(userHome, "Library", "Application Support", "Telvy")
        os.startsWith("windows") -> {
            val appData = env("APPDATA")?.takeIf { it.isNotBlank() }
            if (appData != null) Paths.get(appData, "Telvy") else Paths.get(userHome, "AppData", "Roaming", "Telvy")
        }
        else -> {
            // XDG Base Directory spec: relative paths in XDG_CONFIG_HOME are invalid and must be ignored.
            val xdg = env("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() && Paths.get(it).isAbsolute }
            if (xdg != null) Paths.get(xdg, "telvy") else Paths.get(userHome, ".config", "telvy")
        }
    }
}

/** `C:\…`, `C:/…` or a UNC path `\\server\…`: checked textually so it is host-OS independent. */
private val WindowsAbsolutePath = Regex("""^([A-Za-z]:[\\/]|\\\\)""")

internal fun resolveCacheDir(osName: String, userHome: String, env: (String) -> String?): Path {
    val os = osName.lowercase()
    return when {
        os.startsWith("mac") || os.startsWith("darwin") -> Paths.get(userHome, "Library", "Caches", "Telvy")
        os.startsWith("windows") -> {
            val localAppData = env("LOCALAPPDATA")?.takeIf { WindowsAbsolutePath.containsMatchIn(it) }
            if (localAppData != null) {
                Paths.get(localAppData, "Telvy", "Cache")
            } else {
                Paths.get(userHome, "AppData", "Local", "Telvy", "Cache")
            }
        }
        else -> {
            val xdg = env("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() && Paths.get(it).isAbsolute }
            if (xdg != null) Paths.get(xdg, "telvy") else Paths.get(userHome, ".cache", "telvy")
        }
    }
}
