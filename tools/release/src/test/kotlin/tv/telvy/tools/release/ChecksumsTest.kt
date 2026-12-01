package tv.telvy.tools.release

import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** packaging AC-10: SHA256SUMS is sha256sum-compatible, sorted by name and excludes itself and the manifest pair. */
class ChecksumsTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun dist(): File = temp.newFolder("dist").apply {
        File(this, "telvy-0.1.0.apk").writeText("apk")
        File(this, "Telvy-0.1.0-arm64.dmg").writeText("dmg")
        File(this, "telvy-0.1.0-mapping.txt").writeText("mapping")
        File(this, "telvy-update.json").writeText("{}")
        File(this, "telvy-update.json.sig").writeText("sig")
        File(this, ".DS_Store").writeText("x")
    }

    @Test
    fun packagingAc10WritesSortedSha256sumLines() {
        val dist = dist()
        val harness = ToolHarness(temp.root.toPath())
        assertEquals(0, harness.run("checksums", "--dir", "dist", "--out", "dist/SHA256SUMS"), harness.stderr)
        val lines = File(dist, "SHA256SUMS").readLines()
        assertEquals(
            listOf("Telvy-0.1.0-arm64.dmg", "telvy-0.1.0-mapping.txt", "telvy-0.1.0.apk"),
            lines.map { it.drop(66) }
        )
        assertEquals("${sha256("apk".toByteArray())}  telvy-0.1.0.apk", lines.last())
        // Re-running does not list the previous SHA256SUMS.
        assertEquals(0, harness.run("checksums", "--dir", "dist", "--out", "dist/SHA256SUMS"))
        assertEquals(lines, File(dist, "SHA256SUMS").readLines())
        assertEquals(mapOf("telvy-0.1.0.apk" to sha256("apk".toByteArray())), Checksums.parse(lines.last() + "\n"))
        // The system tool accepts the file (macOS: shasum; Linux: sha256sum).
        val tool = if (File(
                "/usr/bin/shasum"
            ).exists()
        ) {
            arrayOf("shasum", "-a", "256", "-c")
        } else {
            arrayOf("sha256sum", "-c")
        }
        assertContains(sh(dist, *tool, "SHA256SUMS"), "telvy-0.1.0.apk: OK")
    }

    @Test
    fun packagingAc10VerifyDetectsChangesAndExtraFiles() {
        val dist = dist()
        val harness = ToolHarness(temp.root.toPath())
        assertEquals(0, harness.run("checksums", "--dir", "dist", "--out", "dist/SHA256SUMS"))
        assertEquals(0, harness.run("checksums", "--dir", "dist", "--verify", "dist/SHA256SUMS"), harness.stderr)
        File(dist, "telvy-0.1.0.apk").writeText("tampered")
        assertEquals(1, harness.run("checksums", "--dir", "dist", "--verify", "dist/SHA256SUMS"))
        assertContains(harness.stderr, "SHA-256 mismatch: telvy-0.1.0.apk")
        File(dist, "telvy-0.1.0.apk").writeText("apk")
        File(dist, "extra.bin").writeText("x")
        assertEquals(1, harness.run("checksums", "--dir", "dist", "--verify", "dist/SHA256SUMS"))
        assertEquals(2, harness.run("checksums", "--dir", "dist"))
    }
}
