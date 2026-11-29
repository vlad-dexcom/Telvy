import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.TaskAction

/** features-public AC-1: fails on any [FeatureDependencyRules] violation of a `:feature:*` module (part of `check`). */
abstract class FeatureDependenciesCheckTask : DefaultTask() {
    @get:Input
    abstract val featurePath: Property<String>

    /** Declared project dependencies (paths) per configuration name. */
    @get:Input
    abstract val projectDependencies: MapProperty<String, List<String>>

    @TaskAction
    fun check() {
        val violations = FeatureDependencyRules.violations(featurePath.get(), projectDependencies.get())
        if (violations.isNotEmpty()) {
            throw GradleException(
                "${featurePath.get()} breaks the feature dependency rule (plan §2): main code may depend only on " +
                    ":core:*, :data:*-api and :player:api; tests may add only " +
                    "${FeatureDependencyRules.TestProjects.sorted().joinToString()}.\n" + violations.joinToString("\n"),
            )
        }
    }
}
