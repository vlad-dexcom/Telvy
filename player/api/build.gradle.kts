import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult

plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.telvy.compose)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.model)
            implementation(projects.core.common)
            api(libs.kotlinx.coroutines.core)
            api(libs.compose.runtime)
            api(libs.compose.ui)
        }
        commonTest.dependencies {
            implementation(projects.player.testing)
        }
    }
}

// AC-35: :player:api stays platform-neutral — common code only, no engine or extractor on its runtime classpath.
val verifyPlayerApiBoundaries by tasks.registering {
    group = "verification"
    description = "Fails if :player:api has platform source sets or engine artifacts on its runtime classpath."
    val sourceDirs = layout.projectDirectory.dir("src").asFile.listFiles().orEmpty()
        .filter { it.isDirectory && !it.isHidden }
        .map { it.name }
        .sorted()
    // Walk the resolved dependency graphs (no artifact selection needed, so this also works for the Android target).
    val resolved = listOf("desktopRuntimeClasspath", "androidRuntimeClasspath").map { name ->
        configurations.named(name).flatMap { config ->
            config.incoming.resolutionResult.rootComponent.map { root ->
                val seen = mutableSetOf<ResolvedComponentResult>()
                val queue = ArrayDeque(listOf(root))
                while (queue.isNotEmpty()) {
                    val component = queue.removeFirst()
                    if (seen.add(component)) {
                        queue += component.dependencies.filterIsInstance<ResolvedDependencyResult>().map { it.selected }
                    }
                }
                seen.map { it.id.displayName }
            }
        }
    }.reduce { a, b -> a.zip(b) { x, y -> x + y } }
    inputs.property("sourceDirs", sourceDirs)
    inputs.property("runtimeClasspath", resolved)
    doLast {
        val unexpectedDirs = sourceDirs - setOf("commonMain", "commonTest")
        check(unexpectedDirs.isEmpty()) { ":player:api must only contain common code, found $unexpectedDirs" }
        val forbidden = listOf("androidx.media3", "mpv", "net.java.dev.jna", "newpipe")
        val offending = resolved.get().filter { id -> forbidden.any { id.contains(it, ignoreCase = true) } }
        check(offending.isEmpty()) { ":player:api runtime classpath contains engine artifacts: $offending" }
    }
}
tasks.named("check") { dependsOn(verifyPlayerApiBoundaries) }
