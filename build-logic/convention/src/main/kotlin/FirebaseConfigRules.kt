/** crash-reporting §3.5 / AC-22: Firebase client configs are never committed. */
object FirebaseConfigRules {
    val FileNames: Set<String> = setOf("google-services.json", "GoogleService-Info.plist")

    /** Tracked paths (as listed by `git ls-files`) that are Firebase config files. */
    fun committedConfigs(trackedPaths: Collection<String>): List<String> =
        trackedPaths.filter { it.substringAfterLast('/') in FileNames }.sorted()
}
