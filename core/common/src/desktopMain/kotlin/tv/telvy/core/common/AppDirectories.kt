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
