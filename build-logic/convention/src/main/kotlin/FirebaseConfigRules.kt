/** crash-reporting §3.5 / AC-22: Firebase client configs are never committed. */
object FirebaseConfigRules {
    val FileNames: Set<String> = setOf("google-services.json", "GoogleService-Info.plist")

    /**
     * Why the `git ls-files` result cannot be trusted, or null: a non-zero exit (not a repository, `safe.directory`,
     * broken worktree) or an empty listing (a real checkout always tracks files). The check fails closed on either.
     */
    fun gitProblem(exitCode: Int, trackedPaths: Collection<String>): String? = when {
        exitCode != 0 -> "git ls-files failed (exit $exitCode); cannot verify that no Firebase config is committed"
        trackedPaths.isEmpty() -> "git ls-files listed no files; cannot verify that no Firebase config is committed"
        else -> null
    }

    /** Tracked paths (as listed by `git ls-files`) that are Firebase config files. */
    fun committedConfigs(trackedPaths: Collection<String>): List<String> =
        trackedPaths.filter { it.substringAfterLast('/') in FileNames }.sorted()
}
