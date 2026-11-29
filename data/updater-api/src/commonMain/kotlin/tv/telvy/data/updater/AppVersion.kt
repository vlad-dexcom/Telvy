package tv.telvy.data.updater

/** MAJOR.MINOR.PATCH, digits only, no prerelease/build suffix. Comparable numerically. */
public data class AppVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<AppVersion> {
    init {
        require(major >= 0 && minor >= 0 && patch >= 0) { "Version components must be non-negative" }
    }

    override fun compareTo(other: AppVersion): Int =
        compareValuesBy(this, other, AppVersion::major, AppVersion::minor, AppVersion::patch)

    override fun toString(): String = "$major.$minor.$patch"

    public companion object {
        // No leading zeros (except "0"), at most 9 digits per component so it always fits in an Int.
        private val Pattern = Regex("""(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})""")

        /** Parses exactly `MAJOR.MINOR.PATCH`; null for anything else, e.g. "dev", "1.2", "1.2.3-beta", "01.2.3". */
        public fun parse(text: String): AppVersion? {
            val match = Pattern.matchEntire(text) ?: return null
            val (major, minor, patch) = match.destructured
            return AppVersion(major.toInt(), minor.toInt(), patch.toInt())
        }
    }
}
