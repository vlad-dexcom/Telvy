import org.gradle.api.Project
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.language.base.plugins.LifecycleBasePlugin

/**
 * Modules that must never see the NewPipe engine (youtube-newpipe spec AC-1, plan §2 dependency rule), including the
 * test helpers feature tests use.
 */
internal fun Project.requiresYouTubeApiIsolation(): Boolean =
    path == ":data:youtube-api" || path == ":data:youtube-testing" || path.startsWith(":feature:")

private val forbiddenArtifacts = listOf(Regex("^com\\.github\\.TeamNewPipe"), Regex("^org\\.mozilla:rhino"))

/**
 * Registers `verifyYouTubeApiIsolation` and wires it into `check`: fails if NewPipeExtractor (or its JitPack forks) or
 * Rhino is in this module's Android or Desktop compile/runtime dependency graph, main or test.
 */
internal fun Project.registerYouTubeApiIsolationCheck() {
    val configurationNames = listOf(
        "desktopCompileClasspath",
        "desktopRuntimeClasspath",
        "androidCompileClasspath",
        "androidRuntimeClasspath",
        "desktopTestRuntimeClasspath",
        "androidHostTestRuntimeClasspath",
    )
    val modulePath = path
    val task = tasks.register("verifyYouTubeApiIsolation") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "Fails if NewPipeExtractor or Rhino is resolved by this module (youtube-newpipe AC-1)."
        // Android-only modules (telvy.kmp.android) have no desktop configurations.
        val resolved = configurationNames.filter { configurations.findByName(it) != null }.map { name ->
            configurations.named(name).flatMap { config ->
                config.incoming.resolutionResult.rootComponent.map { root -> root.allComponentIds() }
            }
        }.reduce { a, b -> a.zip(b) { x, y -> x + y } }
        inputs.property("components", resolved)
        doLast {
            val offending = resolved.get().filter { id -> forbiddenArtifacts.any { it.containsMatchIn(id) } }.distinct()
            check(offending.isEmpty()) { "$modulePath must not depend on NewPipeExtractor/Rhino, found $offending" }
        }
    }
    tasks.named(LifecycleBasePlugin.CHECK_TASK_NAME) { dependsOn(task) }
}

// Walks the resolved graph without selecting artifacts, so it also works for the Android target.
private fun ResolvedComponentResult.allComponentIds(): List<String> {
    val seen = mutableSetOf<ResolvedComponentResult>()
    val queue = ArrayDeque(listOf(this))
    while (queue.isNotEmpty()) {
        val component = queue.removeFirst()
        if (seen.add(component)) {
            queue += component.dependencies.filterIsInstance<ResolvedDependencyResult>().map { it.selected }
        }
    }
    return seen.map { it.id.displayName }
}
