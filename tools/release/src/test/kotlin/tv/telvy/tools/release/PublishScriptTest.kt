package tv.telvy.tools.release

import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * packaging AC-13: publish.sh refuses unverified output or a published version, and uploads into a draft in the
 * order artifacts → SHA256SUMS → manifest → signature, then publishes as latest and runs verify-public. `gh`,
 * `update-signer` and `release-tool` are logging stubs; nothing touches GitHub.
 */
class PublishScriptTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val scripts = File(System.getProperty("telvy.release.scriptsDir"))
    private val log get() = File(temp.root, "calls.log")

    private fun stub(bin: File, name: String, body: String) =
        File(bin, name).apply { writeText("#!/bin/bash\necho \"$name \$*\" >> \"${log.path}\"\n$body\n") }
            .setExecutable(true)

    /** A copy of tools/release in a fake repository with a complete dist/. */
    private fun repository(): Pair<File, File> {
        val root = temp.newFolder()
        val release = File(root, "tools/release").apply { mkdirs() }
        listOf("common.sh", "publish.sh").forEach { File(scripts, it).copyTo(File(release, it)).setExecutable(true) }
        File(scripts, "notes").copyRecursively(File(release, "notes"))
        val dist = File(root, "dist").apply { mkdirs() }
        listOf(
            "telvy-0.1.0.apk",
            "Telvy-0.1.0-arm64.dmg",
            "telvy-0.1.0-mapping.txt",
            "SHA256SUMS",
            "telvy-update.json",
            "telvy-update.json.sig"
        ).forEach { File(dist, it).writeText(it) }
        val bin = File(root, ".stub-bin").apply { mkdirs() }
        stub(
            bin,
            "gh",
            "if [[ \"$1 $2\" == \"release view\" ]]; then\n" +
                "  [[ -n \"\${GH_VIEW:-}\" ]] && echo \"\$GH_VIEW\" && exit 0\n  exit 1\nfi",
        )
        stub(bin, "update-signer", "exit \${SIGNER_EXIT:-0}")
        stub(bin, "release-tool", "[[ \"$1\" == checksums ]] && exit \${CHECKSUMS_EXIT:-0}; exit 0")
        return root to bin
    }

    private fun publish(vararg args: String, env: Map<String, String> = emptyMap()): Pair<Int, String> {
        val (root, bin) = repository()
        val builder = ProcessBuilder(listOf("bash", "tools/release/publish.sh") + args).directory(root)
            .redirectErrorStream(true)
        builder.environment().apply {
            put("PATH", "${bin.path}:/usr/bin:/bin")
            put("RELEASE_TOOL", File(bin, "release-tool").path)
            put("UPDATE_SIGNER", File(bin, "update-signer").path)
            listOf("GITHUB_ACTIONS", "GITHUB_REPOSITORY", "TELVY_RELEASE_REPO").forEach(::remove)
            putAll(env)
        }
        val process = builder.start()
        val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
        return process.waitFor() to output
    }

    private fun calls(): List<String> = if (log.exists()) log.readLines() else emptyList()

    private val expectedChanges = listOf(
        "gh release create v0.1.0 --repo vlad-dexcom/Telvy --draft --verify-tag --title Telvy 0.1.0 " +
            "--notes-file tools/release/notes/0.1.0.en.txt",
        "gh release upload v0.1.0 --repo vlad-dexcom/Telvy --clobber dist/telvy-0.1.0.apk dist/Telvy-0.1.0-arm64.dmg " +
            "dist/telvy-0.1.0-mapping.txt",
        "gh release upload v0.1.0 --repo vlad-dexcom/Telvy --clobber dist/SHA256SUMS",
        "gh release upload v0.1.0 --repo vlad-dexcom/Telvy --clobber dist/telvy-update.json",
        "gh release upload v0.1.0 --repo vlad-dexcom/Telvy --clobber dist/telvy-update.json.sig",
        "gh release edit v0.1.0 --repo vlad-dexcom/Telvy --draft=false --latest",
    )

    @Test
    fun packagingAc13DryRunPrintsThePlannedCommandsInOrderAndChangesNothing() {
        val (code, output) = publish("--dry-run", "0.1.0")
        assertEquals(0, code, output)
        val planned = output.lines().filter { it.startsWith("+ ") }.map { it.removePrefix("+ ") }
        // Printed shell-quoted, so the title with a space can be pasted as one argument.
        assertEquals(
            expectedChanges.map { it.replace("--title Telvy 0.1.0", "--title Telvy\\ 0.1.0") },
            planned.dropLast(1),
        )
        assertContains(planned.last(), "env -u GH_TOKEN -u GITHUB_TOKEN ")
        assertContains(planned.last(), "verify-public --version 0.1.0 --dist dist")
        assertEquals(
            listOf(
                "update-signer verify --embedded --manifest dist/telvy-update.json --sig dist/telvy-update.json.sig " +
                    "--artifacts dist",
                "release-tool checksums --dir dist --verify dist/SHA256SUMS",
                "gh release view v0.1.0 --repo vlad-dexcom/Telvy --json isDraft --jq .isDraft"
            ),
            calls(),
        )
    }

    @Test
    fun packagingAc13UploadsIntoTheDraftWithTheManifestLastThenVerifiesPublicly() {
        val (code, output) = publish("0.1.0")
        assertEquals(0, code, output)
        val ghChanges = calls().filter { it.startsWith("gh ") && !it.startsWith("gh release view") }
        assertEquals(expectedChanges, ghChanges)
        assertEquals("release-tool verify-public --version 0.1.0 --dist dist", calls().last())
    }

    @Test
    fun packagingAc13RefusesWhenVerificationFails() {
        val (code, output) = publish("0.1.0", env = mapOf("SIGNER_EXIT" to "1"))
        assertEquals(1, code)
        assertContains(output, "update-signer verify --embedded failed: not publishing")
        assertTrue(calls().none { it.startsWith("gh ") })
        log.delete()
        val sums = publish("0.1.0", env = mapOf("CHECKSUMS_EXIT" to "1"))
        assertEquals(1, sums.first)
        assertContains(sums.second, "SHA256SUMS does not match")
        assertTrue(calls().none { it.startsWith("gh ") })
    }

    @Test
    fun packagingAc13RefusesAnAlreadyPublishedVersionButResumesADraft() {
        val (code, output) = publish("0.1.0", env = mapOf("GH_VIEW" to "false"))
        assertEquals(1, code)
        assertContains(output, "release v0.1.0 is already published")
        assertFalse(calls().any { it.startsWith("gh release upload") || it.startsWith("gh release create") })
        log.delete()
        val draft = publish("--dry-run", "0.1.0", env = mapOf("GH_VIEW" to "true"))
        assertEquals(0, draft.first, draft.second)
        assertFalse(draft.second.contains("gh release create"))
        val badVersion = publish("0.1")
        assertEquals(1, badVersion.first)
        assertContains(badVersion.second, "version must be MAJOR.MINOR.PATCH")
    }

    @Test
    fun releaseCiAc6DryRunHonoursTheRehearsalRepository() {
        val rehearsal = "vlad-dexcom/telvy-release-rehearsal"
        val env = mapOf(
            "TELVY_RELEASE_REPO" to rehearsal,
            "GITHUB_ACTIONS" to "true",
            "GITHUB_REPOSITORY" to rehearsal,
        )
        val (code, output) = publish("--dry-run", "0.1.0", env = env)
        assertEquals(0, code, output)
        val planned = output.lines().filter { it.startsWith("+ ") }
        assertEquals(expectedChanges.size + 1, planned.size, output)
        assertTrue(planned.dropLast(1).all { "--repo $rehearsal " in it }, output)
        assertContains(planned.last(), "verify-public --version 0.1.0 --dist dist --repo $rehearsal")
        assertFalse("vlad-dexcom/Telvy" in planned.joinToString("\n"), output)
        assertContains(calls(), "gh release view v0.1.0 --repo $rehearsal --json isDraft --jq .isDraft")
    }

    @Test
    fun releaseCiNit1RehearsalOverrideIsRefusedInTheRealRepository() {
        val inReal = publish(
            "--dry-run",
            "0.1.0",
            env = mapOf("TELVY_RELEASE_REPO" to "attacker/fork", "GITHUB_REPOSITORY" to "vlad-dexcom/Telvy"),
        )
        assertEquals(1, inReal.first, inReal.second)
        assertContains(inReal.second, "refused in vlad-dexcom/Telvy")
        val foreign = publish(
            "--dry-run",
            "0.1.0",
            env = mapOf(
                "TELVY_RELEASE_REPO" to "attacker/fork",
                "GITHUB_ACTIONS" to "true",
                "GITHUB_REPOSITORY" to "vlad-dexcom/telvy-release-rehearsal",
            ),
        )
        assertEquals(1, foreign.first, foreign.second)
        assertContains(foreign.second, "not the repository this workflow runs in")
        val malformed = publish("--dry-run", "0.1.0", env = mapOf("TELVY_RELEASE_REPO" to "a/b; rm -rf /"))
        assertEquals(1, malformed.first)
        assertTrue(calls().none { it.startsWith("gh ") })
        // The default in the real repository's workflow is accepted.
        val real = publish(
            "--dry-run",
            "0.1.0",
            env = mapOf(
                "TELVY_RELEASE_REPO" to "vlad-dexcom/Telvy",
                "GITHUB_ACTIONS" to "true",
                "GITHUB_REPOSITORY" to "vlad-dexcom/Telvy",
            ),
        )
        assertEquals(0, real.first, real.second)
    }
}
