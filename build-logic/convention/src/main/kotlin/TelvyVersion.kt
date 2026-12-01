/**
 * packaging §3.1: the single app version (`telvy.version` in `gradle.properties`, `MAJOR.MINOR.PATCH`).
 * `versionCode = MAJOR * 10000 + MINOR * 100 + PATCH` (minor and patch `0..99`, major `0..99`), as in
 * `docs/updates.md`; macOS needs a non-zero CFBundle major, so its bundle version is `1.0.<versionCode>`
 * (§7 decision 1) and the app reads its real version from the `telvy-version.properties` resource.
 */
data class TelvyVersion(val versionName: String, val major: Int, val minor: Int, val patch: Int) {
    val versionCode: Int get() = major * MAJOR_FACTOR + minor * MINOR_FACTOR + patch

    /** CFBundle version of the macOS app: `1.0.<versionCode>`, strictly increasing with the version. */
    val macBundleVersion: String get() = "1.0.$versionCode"

    companion object {
        /** Gradle property holding the version (overridable with `-Ptelvy.version=…`). */
        const val PROPERTY: String = "telvy.version"

        /** Jar resource of the desktop app with the line `telvy.version=<versionName>`. */
        const val RESOURCE: String = "telvy-version.properties"

        private const val MAJOR_FACTOR = 10_000
        private const val MINOR_FACTOR = 100
        private const val MAX_PART = 99
        private val FORMAT = Regex("""(0|[1-9]\d?)\.(0|[1-9]\d?)\.(0|[1-9]\d?)""")

        /** Parses `MAJOR.MINOR.PATCH` (no leading zeros, no suffix); throws [IllegalArgumentException] otherwise. */
        fun parse(text: String): TelvyVersion {
            val match = requireNotNull(FORMAT.matchEntire(text)) {
                "$PROPERTY must be MAJOR.MINOR.PATCH with parts 0..$MAX_PART and no leading zeros, got '$text'"
            }
            val (major, minor, patch) = match.destructured
            return TelvyVersion(text, major.toInt(), minor.toInt(), patch.toInt())
        }

        fun macBundleVersion(text: String): String = parse(text).macBundleVersion
    }
}
