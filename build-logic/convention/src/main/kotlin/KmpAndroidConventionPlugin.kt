import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.Sync
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.register
import org.gradle.kotlin.dsl.withType
import org.gradle.process.CommandLineArgumentProvider

private const val ROBOLECTRIC_SDK_PREFIX = "robolectric-sdk"

/**
 * Android-only Kotlin Multiplatform library (code in `androidMain`, tests in `androidHostTest`), for engine modules
 * that must not be resolvable from Desktop. Same settings as `telvy.kmp.library` (shared [configureTelvyKmp]).
 *
 * Host tests include Android resources and run Robolectric offline: the `android-all-instrumented` jars for the API
 * levels pinned in the version catalog (`robolectric-sdk<API>`, in the one block of Robolectric pins next to the
 * app's `robolectric-android-all`) are resolved through Gradle, hence covered by dependency verification, and synced
 * into a directory passed as `robolectric.dependency.dir`. Tests without an explicit `@Config(sdk = …)` run on the
 * highest pinned level (host-test targetSdk).
 */
class KmpAndroidConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        val sdks = libs.versionAliases
            .filter { it.replace('.', '-').startsWith(ROBOLECTRIC_SDK_PREFIX) }
            .associate { it.replace('.', '-').removePrefix(ROBOLECTRIC_SDK_PREFIX).toInt() to libs.version(it) }
            .toSortedMap()
        check(sdks.isNotEmpty()) { "No $ROBOLECTRIC_SDK_PREFIX<API> versions in the version catalog" }

        configureTelvyKmp(withDesktop = false) {
            isIncludeAndroidResources = true
            targetSdk { version = release(sdks.lastKey()) }
        }

        // One configuration per API level: a single configuration would resolve only the highest version of the module.
        val artifact = libs.library("robolectric-android-all").get()
        val robolectricJars = files(
            sdks.map { (api, version) ->
                configurations.create("robolectricAndroidAll$api") {
                    isCanBeConsumed = false
                    isTransitive = false
                    dependencies.add(project.dependencies.create("${artifact.module}:$version"))
                }
            },
        )
        val syncJars = tasks.register<Sync>("syncRobolectricAndroidAll") {
            from(robolectricJars)
            into(layout.buildDirectory.dir("robolectric-android-all"))
        }
        val jarsDir = layout.buildDirectory.dir("robolectric-android-all").map { it.asFile.absolutePath }
        tasks.withType<Test>().configureEach {
            dependsOn(syncJars)
            inputs.files(robolectricJars).withPropertyName("robolectricAndroidAll")
            systemProperty("robolectric.offline", "true")
            jvmArgumentProviders += CommandLineArgumentProvider {
                listOf("-Drobolectric.dependency.dir=${jarsDir.get()}")
            }
        }
    }
}
