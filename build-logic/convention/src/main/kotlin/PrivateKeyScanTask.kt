import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import javax.inject.Inject

/**
 * Updater AC-39, packaging AC-6: fails if any file tracked by git (`git ls-files`) contains a private key or is a
 * keystore ([PrivateKeyScanRules.checkFile]).
 */
abstract class PrivateKeyScanTask : DefaultTask() {
    /** Root of the git working tree. */
    @get:Internal
    abstract val repositoryDir: DirectoryProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    init {
        group = "verification"
        description = "Fails if a tracked file is a keystore or contains an update-signer key file or a PEM private key."
        // No declared outputs: the tracked file set is only known by asking git, so the task always runs.
    }

    @TaskAction
    fun scan() {
        val root = repositoryDir.get().asFile
        val listing = ByteArrayOutputStream()
        execOperations.exec {
            workingDir = root
            commandLine("git", "ls-files", "-z")
            standardOutput = listing
        }
        val paths = listing.toString(Charsets.UTF_8).split('\u0000').filter { it.isNotEmpty() }
        if (paths.isEmpty()) throw GradleException("git ls-files returned no files; cannot scan for private keys")
        val findings = scanTrackedFiles(root, paths)
        if (findings.isNotEmpty()) {
            throw GradleException(
                "Private key material is tracked by git (remove it and rotate the key, see docs/updates.md):\n" +
                    findings.joinToString("\n"),
            )
        }
        logger.lifecycle("checkNoPrivateKeys: scanned ${paths.size} tracked files, no private keys found")
    }
}

/** Findings of [PrivateKeyScanRules.checkFile] for the tracked [paths] under [root] (oversized files: name only). */
internal fun scanTrackedFiles(root: java.io.File, paths: List<String>): List<String> = paths.flatMap { path ->
    val file = root.resolve(path)
    when {
        !file.isFile -> emptyList()
        file.length() > PrivateKeyScanRules.MAX_SCANNED_BYTES -> PrivateKeyScanRules.checkFile(path, ByteArray(0))
        else -> PrivateKeyScanRules.checkFile(path, file.readBytes())
    }
}
