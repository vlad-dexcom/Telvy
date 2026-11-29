import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.register
import org.gradle.kotlin.dsl.withType
import org.gradle.language.base.plugins.LifecycleBasePlugin
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType

/**
 * Kotlin Multiplatform library with Android and Desktop (JVM) targets.
 *
 * Source sets: `commonMain` → `jvmCommonMain` (JVM code shared by Android and Desktop) → `androidMain` / `desktopMain`,
 * and the same shape for tests (`jvmCommonTest` → `androidHostTest` / `desktopTest`).
 */
class KmpLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        pluginManager.apply("com.android.kotlin.multiplatform.library")
        // Lint for the Android target of KMP libraries only exists with the standalone lint plugin.
        pluginManager.apply("com.android.lint")
        pluginManager.apply("telvy.detekt")
        pluginManager.apply("telvy.kover")

        extensions.configure<KotlinMultiplatformExtension> {
            jvmToolchain(libs.intVersion("jvmToolchain"))
            explicitApi()

            extensions.configure<KotlinMultiplatformAndroidLibraryTarget> {
                namespace = telvyNamespace
                compileSdk = libs.intVersion("android-compileSdk")
                minSdk = libs.intVersion("android-minSdk")
                withHostTest { }
                lint {
                    warningsAsErrors = true
                    abortOnError = true
                    error += "NewApi"
                    // Same policy as the app: versions are Dependabot's job; AndroidX lint jars may target another API.
                    disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
                    disable += "ObsoleteLintCustomCheck"
                }
            }
            jvm("desktop")

            applyDefaultHierarchyTemplate {
                common {
                    group("jvmCommon") {
                        withCompilations {
                            it.platformType == KotlinPlatformType.jvm || it.platformType == KotlinPlatformType.androidJvm
                        }
                    }
                }
            }

            sourceSets.getByName("commonTest").dependencies {
                implementation(libs.library("kotlin-test"))
            }
        }
        configureKotlinCompiler()
        if (requiresYouTubeApiIsolation()) {
            registerYouTubeApiIsolationCheck()
        }
        if (path.startsWith(":feature:")) registerFeatureDependencyCheck()
    }

    /** features-public AC-1: `verifyFeatureDependencies`, part of `check`. */
    private fun Project.registerFeatureDependencyCheck() {
        val verify = tasks.register<FeatureDependenciesCheckTask>("verifyFeatureDependencies") {
            group = "verification"
            description = "Checks that this feature module depends only on :core:*, :data:*-api and :player:api."
            featurePath.set(path)
            projectDependencies.set(
                provider {
                    configurations.filter { FeatureDependencyRules.isChecked(it.name) }.associate { configuration ->
                        configuration.name to configuration.dependencies.withType<ProjectDependency>().map { it.path }
                    }
                },
            )
        }
        plugins.withType<LifecycleBasePlugin> {
            tasks.named(LifecycleBasePlugin.CHECK_TASK_NAME) { dependsOn(verify) }
        }
    }
}
