package tv.telvy.tools.release

import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * release-ci AC-5: `preflight --ci` accepts a pushed tag whose commit is reachable from `origin/main` even when main
 * moved on, rejects everything else of packaging AC-9, and warns about a stale Baseline Profile. Without `--ci` the
 * local rule (`HEAD == origin/main`) still applies.
 */
class PreflightCiTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val profile = "app/android/src/main/generated/baselineProfiles/baseline-prof.txt"

    /** A clone of a bare `origin`: v0.1.0 tagged and pushed, then main moved on; HEAD detached at the tag (as CI). */
    private fun repository(): File {
        val base = temp.newFolder()
        val origin = File(base, "origin.git").apply { mkdirs() }
        git(origin, "init", "-q", "--bare", "-b", "main")
        val repo = File(base, "repo").apply { mkdirs() }
        git(repo, "init", "-q", "-b", "main")
        git(repo, "remote", "add", "origin", origin.path)
        File(repo, "tools/release/notes").mkdirs()
        File(repo, "tools/release/apk-signer-sha256.txt").writeText("ab".repeat(32) + "\n")
        File(repo, profile).apply { parentFile.mkdirs() }.writeText("Lprofile;\n")
        release(repo, "0.1.0")
        git(repo, "commit", "-q", "--allow-empty", "-m", "main moved on")
        git(repo, "push", "-q", "origin", "main")
        git(repo, "checkout", "-q", "--detach", "v0.1.0")
        return repo
    }

    /** Commits version + notes for [version] on the current branch, tags and pushes both. */
    private fun release(repo: File, version: String) {
        File(repo, "gradle.properties").writeText("telvy.version=$version\n")
        File(repo, "tools/release/notes/$version.en.txt").writeText("Notes.\n")
        File(repo, "tools/release/notes/$version.ru.txt").writeText("Заметки.\n")
        git(repo, "add", ".")
        git(repo, "commit", "-q", "-m", "release $version")
        git(repo, "tag", "-a", "v$version", "-m", "Telvy $version")
        git(repo, "push", "-q", "origin", "main", "v$version")
    }

    private fun preflight(repo: File, version: String = "0.1.0", ci: Boolean = true): Pair<Int, String> {
        val harness = ToolHarness(repo.toPath())
        val args = listOf("preflight", "--version", version) + if (ci) listOf("--ci") else emptyList()
        val code = harness.run(*args.toTypedArray())
        return code to harness.stdout + harness.stderr
    }

    @Test
    fun ac5AcceptsTagReachableFromMovedMain() {
        val repo = repository()
        val (code, output) = preflight(repo)
        assertEquals(0, code, output)
        assertContains(output, "preflight OK [ci]: v0.1.0")
        assertContains(output, "Baseline Profile last changed in")
    }

    @Test
    fun ac5WithoutCiTheLocalRuleIsUnchanged() {
        val repo = repository()
        val (code, output) = preflight(repo, ci = false)
        assertEquals(1, code, output)
        assertContains(output, "HEAD is not origin/main")
        assertFalse("Baseline Profile" in output)
    }

    @Test
    fun ac5RejectsTagNotReachableFromMain() {
        val repo = repository()
        git(repo, "checkout", "-q", "-b", "side", "v0.1.0")
        git(repo, "commit", "-q", "--allow-empty", "-m", "side commit")
        git(repo, "tag", "-f", "-a", "v0.1.0", "-m", "moved")
        git(repo, "push", "-q", "-f", "origin", "v0.1.0")
        git(repo, "checkout", "-q", "--detach", "v0.1.0")
        val (code, output) = preflight(repo)
        assertEquals(1, code, output)
        assertContains(output, "HEAD is not reachable from origin/main")
    }

    @Test
    fun ac5RejectsHeadOtherThanTagAndOtherAc9Problems() {
        val repo = repository()
        git(repo, "checkout", "-q", "--detach", "origin/main")
        assertContains(preflight(repo).second, "tag v0.1.0 does not point at HEAD")

        git(repo, "checkout", "-q", "--detach", "v0.1.0")
        File(repo, "stray.txt").writeText("x")
        val (dirtyCode, dirty) = preflight(repo)
        assertEquals(1, dirtyCode)
        assertContains(dirty, "working tree is not clean")
        File(repo, "stray.txt").delete()

        val (versionCode, version) = preflight(repo, version = "0.2.0")
        assertEquals(1, versionCode)
        assertContains(version, "telvy.version is 0.1.0, not 0.2.0")
        assertContains(version, "tag v0.2.0 is missing")
        assertContains(version, "release notes missing: tools/release/notes/0.2.0.en.txt")

        git(repo, "push", "-q", "origin", ":refs/tags/v0.1.0")
        assertContains(preflight(repo).second, "tag v0.1.0 is not pushed to origin at HEAD")
    }

    @Test
    fun ac5WarnsWhenBaselineProfileIsOlderThanPreviousRelease() {
        val repo = repository()
        git(repo, "checkout", "-q", "main")
        release(repo, "0.1.1")
        git(repo, "checkout", "-q", "--detach", "v0.1.1")
        val (staleCode, stale) = preflight(repo, version = "0.1.1")
        assertEquals(0, staleCode, stale)
        assertContains(stale, "warning: the Baseline Profile is not newer than v0.1.0")

        git(repo, "checkout", "-q", "main")
        File(repo, profile).appendText("Lnew;\n")
        release(repo, "0.1.2")
        git(repo, "checkout", "-q", "--detach", "v0.1.2")
        val (freshCode, fresh) = preflight(repo, version = "0.1.2")
        assertEquals(0, freshCode, fresh)
        assertFalse("warning:" in fresh, fresh)
    }
}
