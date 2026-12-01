/** Plan §3.9: the `foss` flavor ships no Google/Firebase proprietary artifacts. */
object FossDependencyRules {
    /** Forbidden groups; their subgroups (e.g. `com.google.firebase.crashlytics`) are forbidden too. */
    val ForbiddenGroups: List<String> = listOf(
        "com.google.firebase",
        "com.google.android.gms",
        "com.google.android.play",
        "com.google.mlkit",
        // Beyond the spec list: Firebase's transport layer and the legacy Fabric/Crashlytics SDKs.
        "com.google.android.datatransport",
        "com.crashlytics.sdk.android",
        "io.fabric.sdk.android",
    )

    /** Project modules that only the `full` flavor may contain (updater spec AC-28: no self-updater in foss). */
    val ForbiddenProjects: List<String> = listOf(":data:updater")

    /** Returns the paths of [projects] (Gradle project paths) that are in [ForbiddenProjects]. */
    fun projectViolations(projects: Collection<String>): List<String> = projects.filter { it in ForbiddenProjects }.sorted()

    /**
     * Every `foss` configuration `checkFossDependencies` resolves (crash-reporting §3.5). AGP creates host-test
     * configurations only for the tested build type (debug), so there is no `fossReleaseUnitTestRuntimeClasspath`.
     */
    val Configurations: List<String> = listOf(
        "fossDebugRuntimeClasspath",
        "fossDebugCompileClasspath",
        "fossReleaseRuntimeClasspath",
        "fossReleaseCompileClasspath",
        "fossBenchmarkReleaseRuntimeClasspath",
        "fossBenchmarkReleaseCompileClasspath",
        "fossDebugUnitTestRuntimeClasspath",
        "fossDebugAndroidTestRuntimeClasspath",
    )

    /** Only these may be absent (no instrumented tests yet); any other missing configuration fails the check. */
    val OptionalConfigurations: Set<String> = setOf("fossDebugAndroidTestRuntimeClasspath")

    /** [Configurations] that are required but not in [available] (fail closed instead of skipping them). */
    fun missingConfigurations(available: Collection<String>): List<String> =
        Configurations.filter { it !in available && it !in OptionalConfigurations }

    /** Returns the `group:name:version` coordinates of [modules] (as `group:name[:version]`) in forbidden groups. */
    fun violations(modules: Collection<String>): List<String> = modules.filter { coordinates ->
        val group = coordinates.substringBefore(':')
        ForbiddenGroups.any { group == it || group.startsWith("$it.") }
    }.sorted()

    /**
     * [violations] and [projectViolations] per configuration, as `configuration: coordinates` / `configuration: path`.
     * Components are `group:name:version` or `project :path` (as resolved by `checkFossDependencies`).
     */
    fun violations(componentsByConfiguration: Map<String, Collection<String>>): List<String> =
        componentsByConfiguration.toSortedMap().flatMap { (configuration, components) ->
            val projects = components.filter { it.startsWith(PROJECT_PREFIX) }.map { it.removePrefix(PROJECT_PREFIX) }
            (violations(components - components.filter { it.startsWith(PROJECT_PREFIX) }.toSet()) +
                projectViolations(projects)).map { "$configuration: $it" }
        }

    private const val PROJECT_PREFIX = "project "
}
