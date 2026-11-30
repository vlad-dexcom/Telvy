/**
 * features-public AC-1 / plan §2 dependency rule for `:feature:*` modules: main code depends only on `:core:*`,
 * `:data:*-api` and `:player:api`; test configurations may add only the test-fixture modules.
 */
object FeatureDependencyRules {
    val TestProjects: Set<String> = setOf(
        ":core:testing",
        ":data:youtube-testing",
        ":player:testing",
        // third-party AC-32.
        ":data:thirdparty-testing",
        // remote-control §3.10 (FakeRemoteControl, FakeRemotePlaybackHub).
        ":data:remote-testing",
    )

    private val declarableSuffixes = listOf("Implementation", "Api", "CompileOnly", "RuntimeOnly")
    private val testConfiguration = Regex("""(^test|Test)(Implementation|Api|CompileOnly|RuntimeOnly)$""")

    /** Configurations whose declared project dependencies are checked (dependency buckets, not resolvable ones). */
    fun isChecked(configuration: String): Boolean =
        declarableSuffixes.any { configuration.endsWith(it) && configuration.length > it.length } ||
            configuration in setOf("api", "implementation", "compileOnly", "runtimeOnly")

    fun isTest(configuration: String): Boolean = testConfiguration.containsMatchIn(configuration)

    fun isAllowedInMain(projectPath: String): Boolean {
        val segments = projectPath.removePrefix(":").split(':')
        if (!projectPath.startsWith(":") || segments.size != 2) return false
        val (group, name) = segments
        return group == "core" || (group == "data" && name.endsWith("-api")) || projectPath == ":player:api"
    }

    /**
     * Violations of [featurePath] for its declared project dependencies per configuration name, as readable lines
     * (`configuration -> :project`), sorted. Unchecked configurations are ignored.
     */
    fun violations(featurePath: String, dependencies: Map<String, Collection<String>>): List<String> =
        dependencies.filterKeys(::isChecked).flatMap { (configuration, projects) ->
            projects.filter { it != featurePath }.filterNot { project ->
                if (isTest(configuration)) project in TestProjects else isAllowedInMain(project)
            }.map { "$configuration -> $it" }
        }.sorted()
}
