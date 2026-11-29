import org.gradle.api.Plugin
import org.gradle.api.Project

/** Compose compiler + Compose Multiplatform Gradle plugin. Apply together with a platform convention. */
class ComposeConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.plugin.compose")
        pluginManager.apply("org.jetbrains.compose")
    }
}
