package tv.telvy.tools.release

import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import kotlin.io.encoding.Base64

/**
 * packaging AC-9: refuses to start a release unless the repository is exactly the tagged `origin/main` commit with
 * a clean tree, the Gradle version matches, the updater has an embedded key, the certificate pin and the release
 * notes exist. Every problem is reported, not only the first.
 */
internal class Preflight(private val env: ReleaseEnvironment) {
    private val root: Path = env.workingDir
    private val problems = mutableListOf<String>()

    fun run(args: List<String>) {
        val version = ReleaseVersion.parse(Options.parse(args, setOf("version")).required("version"))
        checkGit(version)
        checkGradleVersion(version)
        checkEmbeddedKeys()
        runCatching { readPin(root.resolve(PinFile)) }.onFailure { problems += it.message.orEmpty() }
        checkNotes(version)
        if (problems.isNotEmpty()) {
            fail(
                "preflight found ${problems.size} problem(s):\n  " + problems.joinToString("\n  ")
            )
        }
        env.stdout.println("preflight OK: v${version.text} (versionCode ${version.versionCode})")
    }

    private fun git(vararg args: String): ProcessResult = exec(listOf("git") + args, root)

    private fun gitValue(vararg args: String): String? = git(*args).takeIf { it.exitCode == 0 }?.output?.trim()

    private fun checkGit(version: ReleaseVersion) {
        if (git("fetch", "--quiet", "origin", "main").exitCode != 0) problems += "git fetch origin main failed"
        val status = git("status", "--porcelain", "--untracked-files=all")
        val dirty = status.output.lines().filter { it.isNotBlank() }.map { it.drop(PorcelainPrefix) }
            .filterNot { it == "dist/" || it.startsWith("dist/") }
        if (status.exitCode != 0) problems += "git status failed"
        if (dirty.isNotEmpty()) problems += "working tree is not clean (${dirty.size} changed or untracked path(s))"
        val head = gitValue("rev-parse", "HEAD")
        val main = gitValue("rev-parse", "refs/remotes/origin/main")
        if (head == null || head != main) problems += "HEAD is not origin/main"
        val tag = "v${version.text}"
        val localTag = gitValue("rev-parse", "-q", "--verify", "refs/tags/$tag^{commit}")
        when {
            localTag == null -> problems += "tag $tag is missing"
            localTag != head -> problems += "tag $tag does not point at HEAD"
        }
        val remote = gitValue("ls-remote", "origin", "refs/tags/$tag", "refs/tags/$tag^{}").orEmpty().lines()
            .filter { it.isNotBlank() }.associate { line -> line.substringAfter('\t') to line.substringBefore('\t') }
        val remoteCommit = remote["refs/tags/$tag^{}"] ?: remote["refs/tags/$tag"]
        if (remoteCommit != head) problems += "tag $tag is not pushed to origin at HEAD"
    }

    private fun checkGradleVersion(version: ReleaseVersion) {
        val file = root.resolve("gradle.properties")
        val properties = Properties()
        if (Files.isRegularFile(file)) Files.newBufferedReader(file).use(properties::load)
        val gradleVersion = properties.getProperty("telvy.version")
        if (gradleVersion != version.text) {
            problems += "gradle.properties telvy.version is $gradleVersion, not ${version.text}"
        }
    }

    private fun checkEmbeddedKeys() {
        if (env.embeddedPublicKeys.isEmpty()) {
            problems += "UpdateTrust.PUBLIC_KEYS is empty: the updater would reject every release"
            return
        }
        env.embeddedPublicKeys.forEach { text ->
            val bytes = runCatching { Base64.decode(text) }.getOrNull()
            if (bytes == null || bytes.size != Ed25519PublicKeyBytes) {
                problems += "an embedded public key is not Base64 of 32 bytes"
            } else {
                env.stdout.println("Embedded update key fingerprint (SHA-256): ${sha256(bytes)}")
            }
        }
    }

    private fun checkNotes(version: ReleaseVersion) {
        listOf("en", "ru").forEach { language ->
            val file = root.resolve("$NotesDir/${version.text}.$language.txt")
            val text = if (Files.isRegularFile(file)) Files.readString(file) else null
            when {
                text == null -> problems += "release notes missing: $NotesDir/${version.text}.$language.txt"
                text.isBlank() -> problems += "release notes empty: $NotesDir/${version.text}.$language.txt"
                text.length > MaxNotesChars -> problems += "release notes over $MaxNotesChars characters: $language"
            }
        }
    }

    internal companion object {
        const val PinFile = "tools/release/apk-signer-sha256.txt"
        const val NotesDir = "tools/release/notes"
        const val MaxNotesChars = 4000
        const val Ed25519PublicKeyBytes = 32

        /** `XY ` status columns before the path in `git status --porcelain`. */
        const val PorcelainPrefix = 3
    }
}
