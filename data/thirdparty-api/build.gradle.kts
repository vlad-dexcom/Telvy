plugins {
    alias(libs.plugins.telvy.kmp.library)
}

// third-party spec §3.1, AC-32: contracts only (commonMain), no Ktor, serialization or SQLDelight, so :feature:* may
// depend on it.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.model)
            api(projects.player.api)
            implementation(projects.core.common)
            implementation(projects.core.security)
            api(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

// AC-32: common code only, and no Ktor, serialization or SQLDelight artifact on the runtime classpath.
val verifyThirdPartyApiBoundaries by tasks.registering {
    group = "verification"
    description = "Fails if :data:thirdparty-api has platform code or Ktor/serialization/SQLDelight dependencies."
    val sourceDirs = layout.projectDirectory.dir("src").asFile.listFiles().orEmpty()
        .filter { it.isDirectory && !it.isHidden }
        .map { it.name }
        .sorted()
    val resolved = listOf("desktopRuntimeClasspath", "androidRuntimeClasspath").map { name ->
        configurations.named(name).flatMap { config ->
            config.incoming.resolutionResult.rootComponent.map { root ->
                val seen = mutableSetOf<org.gradle.api.artifacts.result.ResolvedComponentResult>()
                val queue = ArrayDeque(listOf(root))
                while (queue.isNotEmpty()) {
                    val component = queue.removeFirst()
                    if (seen.add(component)) {
                        queue += component.dependencies
                            .filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>()
                            .map { it.selected }
                    }
                }
                seen.map { it.id.displayName }
            }
        }
    }.reduce { a, b -> a.zip(b) { x, y -> x + y } }
    inputs.property("sourceDirs", sourceDirs)
    inputs.property("runtimeClasspath", resolved)
    val plugins = provider { project.plugins.map { it.javaClass.name } }
    inputs.property("plugins", plugins)
    doLast {
        check(plugins.get().none { "serialization" in it.lowercase() }) { "kotlinx.serialization plugin applied" }
        val unexpectedDirs = sourceDirs - setOf("commonMain", "commonTest")
        check(unexpectedDirs.isEmpty()) { ":data:thirdparty-api must only contain common code, found $unexpectedDirs" }
        // kotlinx-serialization-core arrives through Compose (:player:api); the JSON format and the plugin may not.
        val forbidden = listOf("io.ktor", "kotlinx-serialization-json", "app.cash.sqldelight")
        val offending = resolved.get().filter { id -> forbidden.any { id.contains(it, ignoreCase = true) } }
        check(offending.isEmpty()) { ":data:thirdparty-api runtime classpath contains $offending" }
    }
}
tasks.named("check") { dependsOn(verifyThirdPartyApiBoundaries) }
