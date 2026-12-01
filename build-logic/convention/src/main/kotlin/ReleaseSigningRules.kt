import java.io.File

/**
 * packaging §3.2: signing of the published `release` build type with the Telvy release keystore. Configured only
 * through the git-ignored `local.properties` or environment variables (env wins per key); with nothing set the
 * `release` build stays unsigned, so `prePr` needs no keys. Error messages name keys, never values.
 */
object ReleaseSigningRules {
    /** `local.properties` keys; the matching environment variable is [envName] of each. */
    val Keys: List<String> = listOf(
        "telvy.release.storeFile",
        "telvy.release.storePassword",
        "telvy.release.keyAlias",
        "telvy.release.keyPassword",
    )

    /** The only build type that may use the release keystore (AC-4). */
    const val BUILD_TYPE: String = "release"

    /** `telvy.release.storeFile` → `TELVY_RELEASE_STORE_FILE`. */
    fun envName(key: String): String = LocalSigningRules.envName(key)

    /** AC-4: whether [buildType] gets the release signing config (never debug/benchmark/profile-generation builds). */
    fun appliesTo(buildType: String): Boolean = buildType == BUILD_TYPE

    sealed interface Result {
        /** Nothing configured: `release` stays unsigned. */
        data object Unsigned : Result

        data class Configured(
            val storeFile: File,
            val storePassword: String,
            val keyAlias: String,
            val keyPassword: String,
        ) : Result {
            override fun toString(): String = "Configured(storeFile=$storeFile, keyAlias=$keyAlias)"
        }

        data class Error(val message: String) : Result
    }

    /**
     * Resolves the keystore from [localProperties] and [env] (non-blank values only). All four keys or none; the
     * keystore must be a file outside [repositoryRoot] (a relative path is resolved against it and so rejected).
     */
    fun resolve(localProperties: Map<String, String>, env: Map<String, String>, repositoryRoot: File): Result {
        val values = Keys.associateWith { key ->
            (env[envName(key)] ?: localProperties[key])?.takeIf { it.isNotBlank() }
        }
        val missing = values.filterValues { it == null }.keys
        if (missing.size == Keys.size) return Result.Unsigned
        if (missing.isNotEmpty()) {
            return Result.Error("Release signing is partially configured; missing: ${missing.joinToString()}")
        }
        val path = File(values.getValue(Keys[0])!!)
        val storeFile = (if (path.isAbsolute) path else File(repositoryRoot, path.path)).canonicalFile
        if (storeFile.toPath().startsWith(repositoryRoot.canonicalFile.toPath())) {
            return Result.Error("${Keys[0]} must point outside the repository")
        }
        if (!storeFile.isFile) return Result.Error("${Keys[0]} is not an existing file")
        return Result.Configured(
            storeFile = storeFile,
            storePassword = values.getValue(Keys[1])!!,
            keyAlias = values.getValue(Keys[2])!!,
            keyPassword = values.getValue(Keys[3])!!,
        )
    }
}
