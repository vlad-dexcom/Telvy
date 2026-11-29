import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

/** Compose Desktop (JVM) application. Packaging details live in the module's `compose.desktop {}` block. */
class DesktopApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.jvm")
        pluginManager.apply("telvy.compose")
        pluginManager.apply("telvy.detekt")
        pluginManager.apply("telvy.kover")

        extensions.configure<KotlinJvmProjectExtension> {
            jvmToolchain(libs.intVersion("jvmToolchain"))
        }
        configureKotlinCompiler()
    }
}
