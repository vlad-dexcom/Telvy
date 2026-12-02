package tv.telvy.tools.release

import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** release-ci AC-6 (`manifest.sh --prebuilt`) and AC-9(b) (`ci/verify-inputs.sh`); no Gradle, no GitHub. */
class CiScriptsTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val scripts = File(System.getProperty("telvy.release.scriptsDir"))
    private val log get() = File(temp.root, "calls.log")

    private fun script(file: File, body: String) = file.apply {
        parentFile.mkdirs()
        writeText("#!/bin/bash\n$body\n")
        setExecutable(true)
    }

    private fun run(dir: File, command: List<String>, env: Map<String, String> = emptyMap()): Pair<Int, String> {
        val builder = ProcessBuilder(command).directory(dir).redirectErrorStream(true)
        builder.environment().putAll(env)
        val process = builder.start()
        val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
        return process.waitFor() to output
    }

    /** A fake repository with manifest.sh, a dist/ of release assets and logging tool stubs. */
    private fun manifestRepository(): Pair<File, Map<String, String>> {
        val root = temp.newFolder()
        val release = File(root, "tools/release").apply { mkdirs() }
        listOf("common.sh", "manifest.sh").forEach { File(scripts, it).copyTo(File(release, it)).setExecutable(true) }
        File(release, "apk-signer-sha256.txt").writeText("ab".repeat(32) + "\n")
        val dist = File(root, "dist").apply { mkdirs() }
        listOf("telvy-0.1.0.apk", "Telvy-0.1.0-arm64.dmg", "SHA256SUMS").forEach { File(dist, it).writeText(it) }
        // AC-6: --prebuilt must never call Gradle; without it the stub succeeds so both runs can be compared.
        script(File(root, "gradlew"), "echo \"gradlew \$*\" >> '${log.path}'\n[[ -z \"\${GRADLE_FAILS:-}\" ]]")
        val bin = File(root, ".stub-bin")
        script(File(bin, "release-tool"), "echo \"release-tool \$*\" >> '${log.path}'")
        script(
            File(bin, "update-signer"),
            "echo \"update-signer \$*\" >> '${log.path}'\n" +
                "out=\"\${@: -1}\"; printf 'manifest for %s\\n' \"\$*\" > \"\$out\"",
        )
        val env = mapOf(
            "RELEASE_TOOL" to File(bin, "release-tool").path,
            "UPDATE_SIGNER" to File(bin, "update-signer").path,
        )
        return root to env
    }

    @Test
    fun ac6PrebuiltNeverCallsGradleAndWritesTheSameManifest() {
        val (root, env) = manifestRepository()
        val manifest = File(root, "dist/telvy-update.json")

        val (plainCode, plainOutput) = run(root, listOf("bash", "tools/release/manifest.sh", "0.1.0"), env)
        assertEquals(0, plainCode, plainOutput)
        assertTrue(log.readLines().any { it.startsWith("gradlew ") }, "without --prebuilt Gradle builds the tools")
        val plain = manifest.readText()
        val plainSigner = log.readLines().filter { it.startsWith("update-signer ") }
        log.delete()
        manifest.delete()

        val prebuilt = run(
            root,
            listOf("bash", "tools/release/manifest.sh", "--prebuilt", "0.1.0"),
            env + ("GRADLE_FAILS" to "1"),
        )
        assertEquals(0, prebuilt.first, prebuilt.second)
        assertFalse(log.readLines().any { it.startsWith("gradlew ") }, "--prebuilt called Gradle")
        assertEquals(plain, manifest.readText())
        assertEquals(plainSigner, log.readLines().filter { it.startsWith("update-signer ") })
        assertContains(log.readText(), "release-tool checksums --dir dist --verify dist/SHA256SUMS")
    }

    @Test
    fun ac6PrebuiltRefusesMissingTools() {
        val (root, env) = manifestRepository()
        val (code, output) = run(
            root,
            listOf("bash", "tools/release/manifest.sh", "--prebuilt", "0.1.0"),
            env + ("UPDATE_SIGNER" to File(root, "missing").path) + ("GRADLE_FAILS" to "1"),
        )
        assertEquals(1, code)
        assertContains(output, "--prebuilt needs executable RELEASE_TOOL and UPDATE_SIGNER")
    }

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    @Test
    fun ac9bVerifyInputsFailsOnOneChangedByte() {
        val dir = temp.newFolder()
        val apk = File(dir, "android-full-release-unsigned.apk").apply { writeBytes(ByteArray(4096) { it.toByte() }) }
        val dmg = File(dir, "Telvy-0.1.0-arm64.dmg").apply { writeBytes(ByteArray(2048) { (it * 3).toByte() }) }
        val verify = File(scripts, "ci/verify-inputs.sh").path
        val args = listOf("bash", verify, apk.name, sha256(apk), dmg.name, sha256(dmg))

        val (okCode, okOutput) = run(dir, args)
        assertEquals(0, okCode, okOutput)

        apk.writeBytes(apk.readBytes().also { it[1000] = (it[1000] + 1).toByte() })
        val (code, output) = run(dir, args)
        assertEquals(1, code, output)
        assertContains(output, "FAILED: ${apk.name}: SHA-256 differs")
        assertContains(output, "OK: ${dmg.name}")
        assertContains(output, "not signing")
    }

    @Test
    fun ac9bVerifyInputsFailsOnMissingFileOrHash() {
        val dir = temp.newFolder()
        val file = File(dir, "a.bin").apply { writeText("a") }
        val verify = File(scripts, "ci/verify-inputs.sh").path
        assertEquals(1, run(dir, listOf("bash", verify, "missing.bin", sha256(file))).first)
        val (emptyCode, emptyOutput) = run(dir, listOf("bash", verify, file.name, ""))
        assertEquals(1, emptyCode)
        assertContains(emptyOutput, "missing or malformed")
        assertEquals(1, run(dir, listOf("bash", verify, file.name)).first)
    }

    @Test
    fun ac6VerifyPublicRejectsMalformedRepository() {
        val harness = ToolHarness(temp.root.toPath())
        assertEquals(2, harness.run("verify-public", "--version", "0.1.0", "--dist", "dist", "--repo", "a/b/c"))
        assertContains(harness.stderr, "--repo must be <owner>/<name>")
    }
}
