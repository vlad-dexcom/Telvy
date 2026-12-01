import com.android.build.api.dsl.KotlinMultiplatformAndroidHostTest
import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.gradle.api.Project
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.register
import org.gradle.kotlin.dsl.withType
import org.gradle.language.base.plugins.LifecycleBasePlugin
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType

/**
 * Shared setup of `telvy.kmp.library` (Android + Desktop) and `telvy.kmp.android` (Android only): plugins, explicit
 * API, Android target (namespace, SDKs, lint policy), host tests, the `jvmCommon` source-set group and compiler
 * options. Both conventions go through here so their lint/detekt/Kover settings cannot drift apart.
 */
internal fun Project.configureTelvyKmp(
    withDesktop: Boolean,
    hostTest: KotlinMultiplatformAndroidHostTest.() -> Unit = {},
) {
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
            withHostTest {
                // Host tests that compose real Android views (e.g. :app:shared's dispatcher Back test) need the
                // library resources of their dependencies (androidx R classes) on the classpath.
                isIncludeAndroidResources = true
                hostTest()
            }
            lint {
                warningsAsErrors = true
                abortOnError = true
                error += "NewApi"
                // Same policy as the app: versions are Dependabot's job; AndroidX lint jars may target another API.
                disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
                disable += "ObsoleteLintCustomCheck"
            }
        }
        if (withDesktop) {
            jvm("desktop")
            applyDefaultHierarchyTemplate {
                common {
                    group("jvmCommon") {
                        withCompilations {
                            it.platformType == KotlinPlatformType.jvm ||
                                it.platformType == KotlinPlatformType.androidJvm
                        }
                    }
                }
            }
        }

        sourceSets.getByName("commonTest").dependencies {
            implementation(libs.library("kotlin-test"))
        }
    }
    configureKotlinCompiler()
    registerTelvyModuleChecks()
}

/**
 * Path-based module checks, registered by every KMP convention (library and Android-only), so a `:feature:*` or
 * YouTube-API module stays covered whichever convention it uses.
 */
internal fun Project.registerTelvyModuleChecks() {
    if (requiresYouTubeApiIsolation()) registerYouTubeApiIsolationCheck()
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
