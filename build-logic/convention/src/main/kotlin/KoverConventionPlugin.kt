import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Kover coverage. On the root project it also aggregates every subproject that applies Kover,
 * so `./gradlew koverHtmlReport koverXmlReport` produces one merged report.
 */
class KoverConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.kotlinx.kover")

        if (this == rootProject) {
            subprojects {
                val sub = this
                sub.pluginManager.withPlugin("org.jetbrains.kotlinx.kover") {
                    rootProject.dependencies.add("kover", rootProject.dependencyFactory.createProjectDependency(sub.path))
                }
            }
        }
    }
}
