import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Fails on any [ManifestSecurityRules] violation in a variant's merged manifest, including components merged from
 * libraries (app-shells AC-16), and on a flavor applicationId other than tv.telvy / tv.telvy.foss (AC-17).
 */
@CacheableTask
abstract class ManifestSecurityCheckTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    /** The variant's application ID. */
    @get:Input
    abstract val applicationId: Property<String>

    /** The application ID the flavor must have (AC-17). */
    @get:Input
    abstract val expectedApplicationId: Property<String>

    @get:Input
    abstract val releaseBuild: Property<Boolean>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val violations = buildList {
            if (applicationId.get() != expectedApplicationId.get()) {
                add(
                    ManifestSecurityRules.Violation(
                        "applicationId",
                        "variant applicationId is '${applicationId.get()}', expected '${expectedApplicationId.get()}'",
                    ),
                )
            }
            addAll(ManifestSecurityRules.check(mergedManifest.get().asFile.readText(), applicationId.get(), releaseBuild.get()))
        }
        val text = violations.joinToString("\n") { "[${it.rule}] ${it.message}" }
        report.get().asFile.writeText(text.ifEmpty { "OK" })
        if (violations.isNotEmpty()) throw GradleException("Merged manifest security check failed:\n$text")
    }
}

/**
 * AC-18: fails if the foss release runtime classpath resolves any [FossDependencyRules.ForbiddenGroups] module or (updater
 * AC-28) any [FossDependencyRules.ForbiddenProjects] project.
 */
abstract class FossDependenciesCheckTask : DefaultTask() {
    @get:Internal
    abstract val rootComponent: Property<ResolvedComponentResult>

    @TaskAction
    fun check() {
        val modules = mutableSetOf<String>()
        val projects = mutableSetOf<String>()
        val seen = mutableSetOf<ResolvedComponentResult>()
        val queue = ArrayDeque(listOf(rootComponent.get()))
        while (queue.isNotEmpty()) {
            val component = queue.removeFirst()
            if (!seen.add(component)) continue
            (component.id as? ModuleComponentIdentifier)?.let { modules += "${it.group}:${it.module}:${it.version}" }
            (component.id as? ProjectComponentIdentifier)?.let { projects += it.projectPath }
            component.dependencies
                .filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>()
                .forEach { queue += it.selected }
        }
        val violations = FossDependencyRules.violations(modules)
        if (violations.isNotEmpty()) {
            throw GradleException("foss must not contain proprietary Google/Firebase artifacts:\n" + violations.joinToString("\n"))
        }
        val projectViolations = FossDependencyRules.projectViolations(projects)
        if (projectViolations.isNotEmpty()) {
            throw GradleException("foss must not contain full-only modules:\n" + projectViolations.joinToString("\n"))
        }
    }
}

/** AC-19: fails if `network_security_config.xml` is overridden outside `src/main` or weakens HTTPS/trust (AC-19). */
@CacheableTask
abstract class NetworkSecurityConfigCheckTask : DefaultTask() {
    @get:Internal
    abstract val sourceRoot: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val configFiles: ConfigurableFileCollection

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val root = sourceRoot.get().asFile
        val files = configFiles.files
        val problems = buildList {
            addAll(NetworkSecurityConfigRules.checkLocations(files.map { it.relativeTo(root).invariantSeparatorsPath }))
            files.firstOrNull { it.relativeTo(root).invariantSeparatorsPath == NetworkSecurityConfigRules.MAIN_PATH }
                ?.let { addAll(NetworkSecurityConfigRules.check(it.readText())) }
        }
        report.get().asFile.writeText(problems.joinToString("\n").ifEmpty { "OK" })
        if (problems.isNotEmpty()) throw GradleException("Network security config check failed:\n" + problems.joinToString("\n"))
    }
}
