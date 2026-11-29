import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject

/**
 * app-shells AC-21a: the jlinked runtime of the packaged Desktop app contains every JDK module the app's classpath
 * needs. Runs `jdeps --print-module-deps` (as Compose's `suggestRuntimeModules` does) and fails if any reported module
 * is not in `nativeDistributions.modules` (part of `check`). A missing module only fails at runtime in the packaged
 * app, e.g. `NoClassDefFoundError: java/sql/DriverManager` from the SQLite driver without `java.sql`.
 */
@CacheableTask
abstract class RuntimeModulesCheckTask : DefaultTask() {
    @get:Inject
    abstract val execOperations: ExecOperations

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val jdeps: RegularFileProperty

    /** The app's own jar; jdeps follows its dependencies through [classpath]. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mainJar: RegularFileProperty

    @get:Classpath
    abstract val classpath: ConfigurableFileCollection

    @get:Input
    abstract val jvmVersion: Property<Int>

    /** The modules the runtime image is linked with (Compose's defaults included). */
    @get:Input
    abstract val declaredModules: ListProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val jars = classpath.files.filter(File::exists)
        val output = ByteArrayOutputStream()
        execOperations.exec {
            executable = jdeps.get().asFile.absolutePath
            args(
                "--print-module-deps",
                "--ignore-missing-deps",
                "--multi-release",
                jvmVersion.get().toString(),
                "--class-path",
                jars.joinToString(File.pathSeparator),
            )
            args(mainJar.get().asFile.absolutePath)
            standardOutput = output
        }
        val required = RuntimeModulesRules.parseJdeps(output.toString())
        val missing = RuntimeModulesRules.missing(required, declaredModules.get())
        report.get().asFile.writeText(required.sorted().joinToString("\n"))
        if (missing.isNotEmpty()) {
            throw GradleException(
                "The packaged Desktop runtime lacks JDK modules the app needs: ${missing.joinToString()}. " +
                    "Add them to compose.desktop.application.nativeDistributions.modules(...).",
            )
        }
    }
}

internal object RuntimeModulesRules {
    /** The last non-blank line of `jdeps --print-module-deps`: comma-separated module names. */
    fun parseJdeps(output: String): Set<String> =
        output.lineSequence().map(String::trim).lastOrNull(String::isNotEmpty)
            ?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)?.toSet()
            .orEmpty()

    /** Required modules not declared; `java.base` is always linked. */
    fun missing(required: Set<String>, declared: Collection<String>): List<String> =
        (required - declared.toSet() - "java.base").sorted()
}
