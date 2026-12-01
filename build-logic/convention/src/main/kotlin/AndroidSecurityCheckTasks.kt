import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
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

    /** tv-performance §5: the Baseline Profile generation build may keep a DUMP-guarded ProfileInstallReceiver. */
    @get:Input
    abstract val profileGenerationBuild: Property<Boolean>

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
            addAll(
                ManifestSecurityRules.check(
                    mergedManifest.get().asFile.readText(),
                    applicationId.get(),
                    releaseBuild.get(),
                    profileGenerationBuild.get(),
                ),
            )
        }
        val text = violations.joinToString("\n") { "[${it.rule}] ${it.message}" }
        report.get().asFile.writeText(text.ifEmpty { "OK" })
        if (violations.isNotEmpty()) throw GradleException("Merged manifest security check failed:\n$text")
    }
}

/**
 * Components reachable from [root] (excluding [root] itself): `group:name:version` for modules, `project :path` for
 * projects.
 */
internal fun reachableComponents(root: ResolvedComponentResult): Set<String> {
    val components = mutableSetOf<String>()
    val seen = mutableSetOf<ResolvedComponentResult>()
    val queue = ArrayDeque(listOf(root))
    while (queue.isNotEmpty()) {
        val component = queue.removeFirst()
        if (!seen.add(component)) continue
        if (component !== root) {
            when (val id = component.id) {
                is ModuleComponentIdentifier -> components += "${id.group}:${id.module}:${id.version}"
                is ProjectComponentIdentifier -> components += "project ${id.projectPath}"
            }
        }
        component.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach { queue += it.selected }
    }
    return components
}

/** Resolves named configurations (configuration name → root component) and checks their component graphs. */
abstract class DependencyGraphCheckTask : DefaultTask() {
    @get:Internal
    abstract val rootComponents: MapProperty<String, ResolvedComponentResult>

    protected fun componentsByConfiguration(): Map<String, Set<String>> =
        rootComponents.get().mapValues { (_, root) -> reachableComponents(root) }
}

/**
 * app-shells AC-18 / crash-reporting AC-18: fails if any `foss` configuration ([FossDependencyRules.Configurations])
 * resolves a [FossDependencyRules.ForbiddenGroups] module or (updater AC-28) a [FossDependencyRules.ForbiddenProjects]
 * project.
 */
abstract class FossDependenciesCheckTask : DependencyGraphCheckTask() {
    /** [FossDependencyRules.Configurations] that exist in the project. */
    @get:Input
    abstract val availableConfigurations: ListProperty<String>

    @TaskAction
    fun check() {
        val missing = FossDependencyRules.missingConfigurations(availableConfigurations.get())
        if (missing.isNotEmpty()) {
            throw GradleException("checkFossDependencies cannot check missing foss configurations: " + missing.joinToString())
        }
        logger.info("checkFossDependencies resolved: " + rootComponents.get().keys.sorted().joinToString())
        val violations = FossDependencyRules.violations(componentsByConfiguration())
        if (violations.isNotEmpty()) {
            throw GradleException("foss must not contain proprietary Google/Firebase artifacts or full-only modules:\n" + violations.joinToString("\n"))
        }
    }
}

/** crash-reporting AC-17: fails if fullReleaseRuntimeClasspath has a [FullDependencyRules.ForbiddenModules] module. */
abstract class FullDependenciesCheckTask : DependencyGraphCheckTask() {
    @TaskAction
    fun check() {
        val violations = componentsByConfiguration().values.flatMap { FullDependencyRules.violations(it) }.distinct()
        if (violations.isNotEmpty()) {
            throw GradleException("full must ship Crashlytics only (no Analytics/NDK/Perf/Remote Config):\n" + violations.joinToString("\n"))
        }
    }
}

/** crash-reporting AC-14: fails if a checked configuration resolves a networking library or `:core:network`. */
abstract class NoNetworkDependenciesCheckTask : DependencyGraphCheckTask() {
    @TaskAction
    fun check() {
        val violations = componentsByConfiguration().values.flatMap { NoNetworkDependencyRules.violations(it) }.distinct()
        if (violations.isNotEmpty()) {
            throw GradleException("crash reporting must have no network dependency:\n" + violations.joinToString("\n"))
        }
    }
}

/** crash-reporting AC-18: a `foss` variant has no Firebase/GMS manifest entry, resource or enabled task. */
@CacheableTask
abstract class FossNoGoogleServicesCheckTask : DefaultTask() {
    @get:Input
    abstract val variantName: Property<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    /** The variant's runtime symbol list (R.txt): every resource the APK defines. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val symbolList: RegularFileProperty

    /** Names of this variant's Google-services/Crashlytics tasks that are enabled. */
    @get:Input
    abstract val enabledFirebaseTasks: ListProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val violations = FossArtifactRules.violations(
            variant = variantName.get(),
            mergedManifestXml = mergedManifest.get().asFile.readText(),
            symbolList = symbolList.get().asFile.readText(),
            enabledTaskNames = enabledFirebaseTasks.get(),
        )
        val text = violations.joinToString("\n")
        report.get().asFile.writeText(text.ifEmpty { "OK" })
        if (violations.isNotEmpty()) throw GradleException("${variantName.get()} contains Google services:\n$text")
    }
}

/**
 * crash-reporting AC-22: fails if git tracks a google-services.json or GoogleService-Info.plist, and fails closed if
 * `git ls-files` itself fails or lists nothing.
 */
abstract class FirebaseConfigCommittedCheckTask : DefaultTask() {
    /** `git ls-files` output, one path per entry. */
    @get:Input
    abstract val trackedFiles: ListProperty<String>

    @get:Input
    abstract val gitExitCode: Property<Int>

    @TaskAction
    fun check() {
        FirebaseConfigRules.gitProblem(gitExitCode.get(), trackedFiles.get())?.let { throw GradleException(it) }
        val committed = FirebaseConfigRules.committedConfigs(trackedFiles.get())
        if (committed.isNotEmpty()) {
            throw GradleException("Firebase configs must not be committed (git-ignore them):\n" + committed.joinToString("\n"))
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
