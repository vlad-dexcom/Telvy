import java.io.File

/**
 * Signing of the locally installed, non-debuggable `benchmarkRelease` build (tv-performance §3.1). No key material
 * or password is ever read from a tracked file: an external keystore is configured only through the git-ignored
 * `local.properties` or environment variables, and without one the build is signed with the developer's debug
 * keystore (`~/.android/debug.keystore`), the same key as `debug`, so it installs over a debug build with
 * `adb install -r` and keeps the app data.
 */
object LocalSigningRules {
    /** `local.properties` keys; the matching environment variable is [envName] of each (env wins). */
    val Keys: List<String> = listOf(
        "telvy.signing.storeFile",
        "telvy.signing.storePassword",
        "telvy.signing.keyAlias",
        "telvy.signing.keyPassword",
    )

    /** `telvy.signing.storeFile` → `TELVY_SIGNING_STORE_FILE`. */
    fun envName(key: String): String =
        key.replace('.', '_').replace(Regex("([a-z])([A-Z])"), "$1_$2").uppercase()

    sealed interface Result {
        /** No external key configured: use AGP's debug signing config. */
        data object DebugKey : Result

        data class ExternalKey(
            val storeFile: File,
            val storePassword: String,
            val keyAlias: String,
            val keyPassword: String,
        ) : Result {
            override fun toString(): String = "ExternalKey(storeFile=$storeFile, keyAlias=$keyAlias)"
        }

        /** Misconfiguration: the build fails instead of silently falling back to another key. */
        data class Error(val message: String) : Result
    }

    /**
     * Resolves the key from [localProperties] and [env] (non-blank values only; env overrides). All four keys or
     * none must be set; the keystore must exist and lie outside [repositoryRoot]. A relative `storeFile` is resolved
     * against [repositoryRoot] (and is therefore rejected).
     */
    fun resolve(localProperties: Map<String, String>, env: Map<String, String>, repositoryRoot: File): Result {
        val values = Keys.associateWith { key ->
            (env[envName(key)] ?: localProperties[key])?.takeIf { it.isNotBlank() }
        }
        val missing = values.filterValues { it == null }.keys
        if (missing.size == Keys.size) return Result.DebugKey
        if (missing.isNotEmpty()) {
            return Result.Error("Local signing is partially configured; missing: ${missing.joinToString()}")
        }
        val path = File(values.getValue("telvy.signing.storeFile")!!)
        val storeFile = (if (path.isAbsolute) path else File(repositoryRoot, path.path)).canonicalFile
        val root = repositoryRoot.canonicalFile
        if (storeFile.toPath().startsWith(root.toPath())) {
            return Result.Error("telvy.signing.storeFile must be outside the repository: $storeFile")
        }
        if (!storeFile.isFile) return Result.Error("telvy.signing.storeFile does not exist: $storeFile")
        return Result.ExternalKey(
            storeFile = storeFile,
            storePassword = values.getValue("telvy.signing.storePassword")!!,
            keyAlias = values.getValue("telvy.signing.keyAlias")!!,
            keyPassword = values.getValue("telvy.signing.keyPassword")!!,
        )
    }

    /** Parses `local.properties` text (missing file = empty). */
    fun parseProperties(text: String?): Map<String, String> {
        if (text == null) return emptyMap()
        val properties = java.util.Properties()
        properties.load(text.reader())
        return properties.stringPropertyNames().associateWith { properties.getProperty(it) }
    }
}
