package tv.telvy.tools.release

import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** packaging AC-9: preflight refuses anything but a clean, tagged origin/main checkout with all release inputs. */
class PreflightTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val pin = "1ac17d21c3f1fee2e03a194c13b16f682a3b0010ca018e3a5e348e337f02081c"

    /** A clone of a bare `origin` with one commit on main, tagged and pushed as v0.1.0. */
    private fun repository(): File {
        val base = temp.newFolder()
        val origin = File(base, "origin.git").apply { mkdirs() }
        git(origin, "init", "-q", "--bare", "-b", "main")
        val repo = File(base, "repo").apply { mkdirs() }
        git(repo, "init", "-q", "-b", "main")
        git(repo, "remote", "add", "origin", origin.path)
        File(repo, "gradle.properties").writeText("org.gradle.caching=true\ntelvy.version=0.1.0\n")
        File(repo, ".gitignore").writeText("dist/\n")
        File(repo, "tools/release/notes").mkdirs()
        File(repo, "tools/release/apk-signer-sha256.txt").writeText("$pin\n")
        File(repo, "tools/release/notes/0.1.0.en.txt").writeText("First release.\n")
        File(repo, "tools/release/notes/0.1.0.ru.txt").writeText("Первый релиз.\n")
        git(repo, "add", ".")
        git(repo, "commit", "-q", "-m", "release")
        git(repo, "tag", "-a", "v0.1.0", "-m", "Telvy 0.1.0")
        git(repo, "push", "-q", "origin", "main", "v0.1.0")
        return repo
    }

    private fun preflight(repo: File, keys: List<String> = listOf(TestKeys.EmbeddedKey)): Pair<Int, String> {
        val harness = ToolHarness(repo.toPath(), keys)
        val code = harness.run("preflight", "--version", "0.1.0")
        return code to harness.stdout + harness.stderr
    }

    private fun assertRejected(repo: File, reason: String, keys: List<String> = listOf(TestKeys.EmbeddedKey)) {
        val (code, output) = preflight(repo, keys)
        assertEquals(1, code, output)
        assertContains(output, reason)
    }

    @Test
    fun packagingAc9AcceptsTheTaggedCleanOriginMain() {
        val repo = repository()
        File(repo, "dist").mkdirs()
        File(repo, "dist/telvy-0.1.0.apk").writeText("built")
        val (code, output) = preflight(repo)
        assertEquals(0, code, output)
        assertContains(output, "Embedded update key fingerprint (SHA-256): f41840f93e82ee46")
        assertFalse(output.contains("FAILED"))
    }

    @Test
    fun packagingAc9RejectsDirtyTreeAndUntrackedFiles() {
        val repo = repository()
        File(repo, "gradle.properties").appendText("# edit\n")
        assertRejected(repo, "working tree is not clean")
        git(repo, "checkout", "-q", "--", "gradle.properties")
        File(repo, "stray.txt").writeText("x")
        assertRejected(repo, "working tree is not clean")
    }

    @Test
    fun packagingAc9RejectsHeadOtherThanOriginMain() {
        val repo = repository()
        git(repo, "commit", "-q", "--allow-empty", "-m", "local only")
        assertRejected(repo, "HEAD is not origin/main")
    }

    @Test
    fun packagingAc9RejectsMissingOrMisplacedTag() {
        val repo = repository()
        git(repo, "tag", "-d", "v0.1.0")
        assertRejected(repo, "tag v0.1.0 is missing")
        git(repo, "commit", "-q", "--allow-empty", "-m", "next")
        git(repo, "push", "-q", "origin", "main")
        git(repo, "tag", "v0.1.0", "HEAD~1")
        assertRejected(repo, "tag v0.1.0 does not point at HEAD")
        val unpushed = repository().also { File(it.parentFile, "origin.git").deleteRecursively() }
        assertRejected(unpushed, "not pushed to origin")
    }

    @Test
    fun packagingAc9RejectsVersionMismatchAndEmptyKeys() {
        val repo = repository()
        val harness = ToolHarness(repo.toPath())
        assertEquals(1, harness.run("preflight", "--version", "0.2.0"))
        assertContains(harness.stderr, "telvy.version is 0.1.0, not 0.2.0")
        assertRejected(repo, "UpdateTrust.PUBLIC_KEYS is empty", keys = emptyList())
        assertRejected(repo, "not Base64 of 32 bytes", keys = listOf("AAAA"))
        assertEquals(2, harness.run("preflight", "--version", "0.1"))
    }

    @Test
    fun packagingAc9RejectsMissingOrMalformedPinAndMissingNotes() {
        val repo = repository()
        val pinFile = File(repo, "tools/release/apk-signer-sha256.txt")
        pinFile.writeText(pin.uppercase() + "\n")
        git(repo, "commit", "-q", "-am", "bad pin")
        git(repo, "push", "-q", "-f", "origin", "main")
        git(repo, "tag", "-f", "-a", "v0.1.0", "-m", "retag")
        git(repo, "push", "-q", "-f", "origin", "v0.1.0")
        assertRejected(repo, "pin file must hold one line of 64 lower-case hex")
        git(repo, "rm", "-q", "tools/release/apk-signer-sha256.txt", "tools/release/notes/0.1.0.ru.txt")
        git(repo, "commit", "-q", "-m", "remove")
        git(repo, "push", "-q", "-f", "origin", "main")
        git(repo, "tag", "-f", "-a", "v0.1.0", "-m", "retag")
        git(repo, "push", "-q", "-f", "origin", "v0.1.0")
        val (code, output) = preflight(repo)
        assertEquals(1, code)
        assertContains(output, "pin file missing")
        assertContains(output, "release notes missing: tools/release/notes/0.1.0.ru.txt")
        assertFalse(output.contains("HEAD is not origin/main"), output)
    }
}
