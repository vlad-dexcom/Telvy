import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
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
    }
}
