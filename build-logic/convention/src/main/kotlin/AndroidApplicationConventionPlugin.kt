import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

/**
 * Android application (TV + mobile in one APK) using AGP built-in Kotlin.
 * Flavors: `full` (tv.telvy) and `foss` (tv.telvy.foss).
 */
class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.application")
        pluginManager.apply("telvy.compose")
        pluginManager.apply("telvy.detekt")
        pluginManager.apply("telvy.kover")

        extensions.configure<ApplicationExtension> {
            namespace = "tv.telvy"
            compileSdk = libs.intVersion("android-compileSdk")
            defaultConfig {
                applicationId = "tv.telvy"
                minSdk = libs.intVersion("android-minSdk")
                targetSdk = libs.intVersion("android-targetSdk")
            }
            flavorDimensions += "distribution"
            productFlavors {
                create("full") { dimension = "distribution" }
                create("foss") {
                    dimension = "distribution"
                    applicationIdSuffix = ".foss"
                }
            }
            buildTypes {
                getByName("release") {
                    isMinifyEnabled = true
                    isShrinkResources = true
                    isDebuggable = false
                    proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
                }
            }
            buildFeatures {
                compose = true
                buildConfig = false
            }
            lint {
                warningsAsErrors = true
                abortOnError = true
                checkDependencies = true
                error += "NewApi"
                // New dependency versions are handled by Dependabot, not by lint.
                disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
                // AndroidX libraries may ship lint checks built for a different lint API; not actionable here.
                disable += "ObsoleteLintCustomCheck"
            }
        }
        extensions.configure<KotlinAndroidProjectExtension> {
            jvmToolchain(libs.intVersion("jvmToolchain"))
        }
        configureKotlinCompiler()
    }
}
