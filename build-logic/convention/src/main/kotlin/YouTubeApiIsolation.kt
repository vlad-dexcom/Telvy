import org.gradle.api.Project
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.language.base.plugins.LifecycleBasePlugin

/**
 * Modules that must never see the NewPipe engine (youtube-newpipe spec AC-1, plan §2 dependency rule), including the
 * test helpers feature tests use, plus `:data:youtube-innertube` (innertube spec AC-1).
 */
internal fun Project.requiresYouTubeApiIsolation(): Boolean =
    path == ":data:youtube-api" || path == ":data:youtube-testing" || path.startsWith(":feature:") ||
        path == InnerTubePath

private const val InnerTubePath = ":data:youtube-innertube"

private class Forbidden(val pattern: Regex)

private val newPipeArtifacts = listOf(
    Forbidden(Regex("^com\\.github\\.TeamNewPipe")),
    Forbidden(Regex("^org\\.mozilla:rhino")),
)

/**
 * innertube AC-1: the API, its test helpers and the feature modules never see the authenticated implementation or the
 * auth implementation; the API and its test helpers never see Ktor. Feature modules do: `:core:ui` exposes Ktor's
 * `HttpClient` type for image loading (features-public §3.2), so the Ktor rule cannot apply to them. The innertube
 * implementation never sees NewPipe, the database or the settings store.
 */
private fun Project.forbiddenComponents(): List<Forbidden> = when {
    path == InnerTubePath -> newPipeArtifacts + listOf(
        Forbidden(Regex("^project ':data:youtube-newpipe'$")),
        Forbidden(Regex("^project ':core:database'$")),
        Forbidden(Regex("^project ':core:settings'$")),
    )
    path.startsWith(":feature:") -> newPipeArtifacts + implementations
    else -> newPipeArtifacts + implementations + Forbidden(Regex("^io\\.ktor:"))
}

private val implementations = listOf(
    Forbidden(Regex("^project '$InnerTubePath'$")),
    Forbidden(Regex("^project ':data:auth'$")),
)

private val configurationNames = listOf(
    "desktopCompileClasspath",
    "androidCompileClasspath",
    "desktopRuntimeClasspath",
    "androidRuntimeClasspath",
    "desktopTestRuntimeClasspath",
    "androidHostTestRuntimeClasspath",
)

/**
 * Registers `verifyYouTubeApiIsolation` and wires it into `check`: fails if NewPipeExtractor (or its JitPack forks),
 * Rhino or another [forbiddenComponents] entry is in this module's Android or Desktop compile/runtime dependency
 * graph, main or test.
 */
internal fun Project.registerYouTubeApiIsolationCheck() {
    val modulePath = path
    val forbidden = forbiddenComponents()
    val task = tasks.register("verifyYouTubeApiIsolation") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "Fails if a forbidden module/artifact is resolved (youtube-newpipe AC-1, innertube AC-1)."
        val resolved = resolvedIds(configurationNames)
        inputs.property("components", resolved)
        doLast {
            val offending = resolved.get().filter { id -> forbidden.any { it.pattern.containsMatchIn(id) } }.distinct()
            check(offending.isEmpty()) { "$modulePath must not depend on $offending" }
        }
    }
    tasks.named(LifecycleBasePlugin.CHECK_TASK_NAME) { dependsOn(task) }
}

// Android-only modules (telvy.kmp.android) have no desktop configurations.
private fun Project.resolvedIds(names: List<String>) =
    names.filter { configurations.findByName(it) != null }.map { name ->
        configurations.named(name).flatMap { config ->
            config.incoming.resolutionResult.rootComponent.map { root -> root.allComponentIds() }
        }
    }.reduce { a, b -> a.zip(b) { x, y -> x + y } }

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
