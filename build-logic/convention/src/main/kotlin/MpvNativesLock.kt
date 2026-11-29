import java.io.File

/**
 * `player/mpv/natives.lock.toml` (spec player-mpv §3.6). A deliberately tiny TOML subset: `[platforms.<id>]` tables
 * with `key = "string"` / `key = 123` entries and top-level keys of the same form; `#` comments.
 */
data class MpvNativesLock(val global: Map<String, String>, val platforms: Map<String, Map<String, String>>) {
    fun platform(id: String): MpvNativesEntry {
        val values = platforms[id] ?: error("natives.lock.toml has no entry for platform $id")
        fun value(key: String) = values[key] ?: error("natives.lock.toml [$id] is missing '$key'")
        return MpvNativesEntry(
            platform = id,
            url = value("url"),
            sha256 = value("sha256").lowercase(),
            size = value("size").toLong(),
            library = value("library"),
            mpvVersion = value("mpv"),
        )
    }

    /**
     * The platform whose natives this build uses: [current] if the lock has an entry for it, otherwise null — a
     * supported OS without locked natives (e.g. Windows/Linux before their natives are published, spec §7 decision
     * 14) is treated like an unsupported one: no download, empty outputs, engine tests skipped with a message.
     */
    fun nativesPlatform(current: String? = currentPlatform()): String? = current?.takeIf { it in platforms }

    companion object {
        private val TABLE = Regex("""^\[platforms\.([a-z0-9-]+)]$""")
        private val ENTRY = Regex("""^([A-Za-z0-9_-]+)\s*=\s*(?:"([^"]*)"|([0-9]+))$""")

        fun parse(text: String): MpvNativesLock {
            val global = linkedMapOf<String, String>()
            val platforms = linkedMapOf<String, MutableMap<String, String>>()
            var current: MutableMap<String, String> = global
            text.lineSequence().map { it.substringBefore(" #").trim() }.forEachIndexed { index, line ->
                if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
                val table = TABLE.matchEntire(line)
                val entry = ENTRY.matchEntire(line)
                when {
                    table != null -> current = platforms.getOrPut(table.groupValues[1]) { linkedMapOf() }
                    entry != null -> current[entry.groupValues[1]] = entry.groupValues[2].ifEmpty { entry.groupValues[3] }
                    else -> error("natives.lock.toml:${index + 1}: unsupported syntax")
                }
            }
            return MpvNativesLock(global, platforms)
        }

        fun read(file: File): MpvNativesLock = parse(file.readText())

        /** `<os>-<arch>` of the build machine, or null when no natives exist for it (spec §7 decision 10). */
        fun currentPlatform(
            osName: String = System.getProperty("os.name"),
            osArch: String = System.getProperty("os.arch"),
        ): String? {
            val os = when {
                osName.startsWith("Windows", ignoreCase = true) -> "windows"
                osName.startsWith("Mac", ignoreCase = true) -> "macos"
                osName.startsWith("Linux", ignoreCase = true) -> "linux"
                else -> return null
            }
            val arch = when (osArch.lowercase()) {
                "amd64", "x86_64" -> "x64"
                "aarch64", "arm64" -> "arm64"
                else -> return null
            }
            return "$os-$arch".takeIf { it in SUPPORTED }
        }

        val SUPPORTED = setOf("windows-x64", "macos-arm64", "macos-x64", "linux-x64")
    }
}

data class MpvNativesEntry(
    val platform: String,
    val url: String,
    val sha256: String,
    val size: Long,
    val library: String,
    val mpvVersion: String,
)
