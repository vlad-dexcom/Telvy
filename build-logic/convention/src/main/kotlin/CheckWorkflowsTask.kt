import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject

/**
 * release-ci §3.9, AC-1/AC-2: checks every workflow in `.github/workflows/` with [WorkflowRules], then with
 * `actionlint` and `zizmor --offline`. Both linters are mandatory (decision 5): a missing binary fails the task with
 * an install hint (README "Workflow checks").
 */
abstract class CheckWorkflowsTask : DefaultTask() {
    /** Root of the repository (the workflows are in `.github/workflows`). */
    @get:Internal
    abstract val repositoryDir: DirectoryProperty

    /** `PATH` used to find the linters (the Gradle client's `PATH`). */
    @get:Internal
    abstract val searchPath: Property<String>

    @get:Inject
    abstract val execOperations: ExecOperations

    init {
        group = "verification"
        description = "Checks .github/workflows: release-ci structural rules, actionlint and zizmor --offline."
        // No declared outputs: the linters' versions are not inputs, so the task always runs (it takes seconds).
    }

    @TaskAction
    fun check() {
        val root = repositoryDir.get().asFile
        val directory = root.resolve(WORKFLOWS_DIR)
        val workflows = directory.listFiles { file -> file.isFile && file.extension in setOf("yml", "yaml") }
            ?.sortedBy { it.name }.orEmpty()
        if (workflows.isEmpty()) throw GradleException("checkWorkflows: no workflows in $WORKFLOWS_DIR")
        val problems = workflows.flatMap { WorkflowRules.check("$WORKFLOWS_DIR/${it.name}", it.readText()) }
        if (problems.isNotEmpty()) {
            throw GradleException(
                "Workflow rules violated (docs/specs/release-ci.md §3.9):\n" + problems.joinToString("\n"),
            )
        }
        val linters = LINTERS.associateWith { linter ->
            findExecutable(linter.executable, searchPath.get()) ?: throw GradleException(missingHint(linter))
        }
        linters.forEach { (linter, executable) ->
            val output = ByteArrayOutputStream()
            val result = execOperations.exec {
                workingDir = root
                commandLine(listOf(executable.path) + linter.arguments(workflows.map { "$WORKFLOWS_DIR/${it.name}" }))
                standardOutput = output
                errorOutput = output
                isIgnoreExitValue = true
            }
            if (result.exitValue != 0) {
                throw GradleException("${linter.executable} reported findings:\n${output.toString(Charsets.UTF_8)}")
            }
        }
        logger.lifecycle(
            "checkWorkflows: ${workflows.size} workflow(s) pass the structural rules, actionlint and zizmor --offline",
        )
    }

    internal data class Linter(val executable: String, val install: String, val arguments: (List<String>) -> List<String>)

    companion object {
        const val WORKFLOWS_DIR = ".github/workflows"

        internal val LINTERS = listOf(
            Linter("actionlint", "brew install actionlint") { files -> files },
            Linter("zizmor", "brew install zizmor") { _ -> listOf("--offline", "--no-progress", WORKFLOWS_DIR) },
        )

        internal fun missingHint(linter: Linter): String =
            "checkWorkflows needs `${linter.executable}` on PATH (mandatory, release-ci decision 5). Install it with " +
                "`${linter.install}`; versions and alternatives: README, \"Workflow checks\"."

        /** The first executable [name] in [path] (`:`-separated), or null. */
        internal fun findExecutable(name: String, path: String): File? =
            path.split(File.pathSeparatorChar).filter { it.isNotBlank() }
                .map { File(it, name) }
                .firstOrNull { it.isFile && it.canExecute() }
    }
}
