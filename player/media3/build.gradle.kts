import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult

plugins {
    alias(libs.plugins.telvy.kmp.android)
}
// Only the Compose compiler (for the video surface): no Compose Multiplatform resources in this module.
apply(plugin = "org.jetbrains.kotlin.plugin.compose")

kotlin {
    // Manual on-device run of the contract suite (spec §4.1 item 1): connectedAndroidDeviceTest, not part of prePr.
    extensions.configure<KotlinMultiplatformAndroidLibraryTarget> {
        withDeviceTest {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
    }
    sourceSets {
        // Fixtures and the fake upstream are shared by the Robolectric and the on-device contract tests.
        listOf("androidHostTest", "androidDeviceTest").forEach { name ->
            getByName(name) {
                kotlin.srcDir("src/androidSharedTest/kotlin")
                resources.srcDir("src/androidSharedTest/resources")
            }
        }
        androidMain.dependencies {
            api(projects.player.api)
            implementation(projects.core.common)
            implementation(projects.core.network)
            implementation(libs.media3.exoplayer)
            implementation(libs.media3.exoplayer.dash)
            implementation(libs.media3.exoplayer.hls)
            implementation(libs.media3.datasource.okhttp)
            implementation(libs.media3.session)
            implementation(libs.androidx.core.ktx)
            implementation(libs.androidx.activity)
            implementation(libs.compose.foundation)
        }
        getByName("androidHostTest").dependencies {
            implementation(projects.player.testing)
            implementation(libs.media3.test.utils)
            implementation(libs.media3.test.utils.robolectric)
            implementation(libs.robolectric)
            implementation(libs.androidx.test.core)
            implementation(libs.androidx.test.ext.junit)
            implementation(libs.turbine)
            implementation(libs.kotlinx.coroutines.test)
        }
        getByName("androidDeviceTest").dependencies {
            implementation(projects.player.testing)
            implementation(libs.androidx.test.runner)
            implementation(libs.androidx.test.core)
            implementation(libs.androidx.test.ext.junit)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

// AC-8, AC-19, AC-25, AC-26: module boundaries, forbidden APIs and the library manifest.
val verifyPlayerMedia3Boundaries by tasks.registering {
    group = "verification"
    description = "Fails on non-Android source sets, forbidden artifacts/APIs or manifest components in :player:media3."
    val sourceDirs = layout.projectDirectory.dir("src").asFile.listFiles().orEmpty()
        .filter { it.isDirectory && !it.isHidden }
        .map { it.name }
        .sorted()
    val mainSources = fileTree("src/androidMain/kotlin") { include("**/*.kt") }
    val resolved = configurations.named("androidRuntimeClasspath").flatMap { config ->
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
    // The task's outputs as a lazy FileCollection (resolved at execution, also with the configuration cache);
    // the merged manifest is picked out of them in doLast.
    val manifestOutputs: FileCollection = files(tasks.named("processAndroidMainManifest"))
    inputs.property("sourceDirs", sourceDirs)
    inputs.property("runtimeClasspath", resolved)
    inputs.files(mainSources).withPropertyName("mainSources")
    inputs.files(manifestOutputs).withPropertyName("libraryManifestOutputs")
    doLast {
        val androidDirs = setOf("androidMain", "androidHostTest", "androidDeviceTest", "androidSharedTest")
        val unexpectedDirs = sourceDirs - androidDirs
        check(
            unexpectedDirs.isEmpty()
        ) { ":player:media3 must only contain Android source sets, found $unexpectedDirs" }

        val forbiddenArtifacts = listOf(
            Regex("org\\.jetbrains\\.compose\\.material"),
            Regex("newpipe", RegexOption.IGNORE_CASE),
            Regex("mpv", RegexOption.IGNORE_CASE),
            Regex("net\\.java\\.dev\\.jna"),
            Regex("androidx\\.media3:media3-decoder-"),
            Regex("androidx\\.media3:media3-ui"),
            Regex("androidx\\.media3:media3-cast"),
        )
        val offending = resolved.get().filter { id -> forbiddenArtifacts.any { it.containsMatchIn(id) } }
        check(offending.isEmpty()) { ":player:media3 runtime classpath contains forbidden artifacts: $offending" }

        // Media must go through StreamDataSource; cues are rendered in Compose, never by Media3 views.
        val forbiddenApis = listOf(
            "DefaultHttpDataSource",
            "DefaultDataSource",
            "DataSourceBitmapLoader",
            "CacheBitmapLoader",
            "SubtitleView",
            "PlayerView",
            "EventLogger",
        )
        val violations = mainSources.files.flatMap { file ->
            val text = file.readText()
                .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
                .replace(Regex("//.*"), "")
            forbiddenApis.filter { Regex("\\b$it\\b").containsMatchIn(text) }.map { "${file.name}: $it" }
        }
        check(violations.isEmpty()) { ":player:media3 main code uses forbidden APIs: $violations" }

        val manifestText = manifestOutputs.asFileTree.files
            .filter { it.name == "AndroidManifest.xml" && it.invariantSeparatorsPath.contains("/merged_manifest/") }
            .joinToString("\n") { it.readText() }
        check(manifestText.isNotEmpty()) { "merged library manifest not found" }
        val components = listOf("<activity", "<service", "<receiver", "<provider")
            .filter { manifestText.contains(it) }
        check(components.isEmpty()) { ":player:media3 library manifest declares components: $components" }
        val permissions = Regex("<uses-permission[^>]*android:name=\"([^\"]+)\"").findAll(manifestText)
            .map { it.groupValues[1] }.toSet()
        check(permissions - "android.permission.INTERNET" == emptySet<String>()) {
            ":player:media3 manifest adds permissions beyond INTERNET: $permissions"
        }
    }
}
tasks.named("check") { dependsOn(verifyPlayerMedia3Boundaries) }
