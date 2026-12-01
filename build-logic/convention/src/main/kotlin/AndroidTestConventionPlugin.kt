import com.android.build.api.dsl.TestExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

/**
 * Instrumented test module (`com.android.test`, AGP built-in Kotlin) that produces Baseline/Startup Profiles for
 * `:app:android` with the `androidx.baselineprofile` producer plugin (tv-performance §3.2). The module owns no app
 * code and is never packaged into an APK; generation runs only on demand on a connected device or emulator.
 */
class AndroidTestConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.test")
        pluginManager.apply("androidx.baselineprofile")
        pluginManager.apply("telvy.detekt")

        extensions.configure<TestExtension> {
            compileSdk = libs.intVersion("android-compileSdk")
            defaultConfig {
                minSdk = libs.intVersion("android-minSdk")
                targetSdk = libs.intVersion("android-targetSdk")
                testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
            }
            lint {
                warningsAsErrors = true
                abortOnError = true
                disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
                disable += "ObsoleteLintCustomCheck"
            }
        }
        extensions.configure<KotlinAndroidProjectExtension> {
            jvmToolchain(libs.intVersion("jvmToolchain"))
        }
        configureKotlinCompiler()
    }
}
