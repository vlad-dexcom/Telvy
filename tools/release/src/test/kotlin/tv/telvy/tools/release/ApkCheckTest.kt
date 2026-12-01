package tv.telvy.tools.release

import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** packaging AC-2/AC-8 [security]: check-apk accepts only the pinned single-signer release APK. */
class ApkCheckTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val release by lazy { TestSigner(temp.root, "release") }
    private val other by lazy { TestSigner(temp.root, "other") }

    private fun check(apk: File, pin: String = release.certSha256, version: String = "0.1.0"): Pair<Int, ToolHarness> {
        File(temp.root, "pin.txt").writeText("$pin\n")
        val harness = ToolHarness(temp.root.toPath())
        val code = harness.run("check-apk", "--apk", apk.name, "--version", version, "--expected-cert-file", "pin.txt")
        return code to harness
    }

    private fun assertRejected(apk: File, reason: String, pin: String = release.certSha256) {
        val (code, harness) = check(apk, pin)
        assertEquals(1, code, harness.stdout + harness.stderr)
        assertContains(harness.stderr, reason)
        // Nothing but the APK path is printed about files (no keystore, pin file or other path).
        assertEquals("check-apk: ${apk.path}\n", harness.stdout)
    }

    private fun apk(
        name: String,
        manifest: FixtureManifest = FixtureManifest(),
        signers: List<TestSigner> = listOf(release),
        schemes: Schemes = Schemes(),
    ): File = File(temp.root, name).also { FixtureApk.write(it, manifest, signers, schemes) }

    @Test
    fun packagingAc8AcceptsThePinnedReleaseApk() {
        val (code, harness) = check(apk("telvy-0.1.0.apk"))
        assertEquals(0, code, harness.stderr)
        assertContains(harness.stdout, "Signing certificate SHA-256: ${release.certSha256}")
        assertContains(harness.stdout, "check-apk OK: tv.telvy 0.1.0 (versionCode 100)")
        val v2Only = check(apk("v2.apk", schemes = Schemes(v3 = false)))
        assertEquals(0, v2Only.first, v2Only.second.stderr)
    }

    @Test
    fun packagingAc8RejectsWrongCertificateTwoSignersUnsignedAndV1Only() {
        assertRejected(apk("other.apk", signers = listOf(other)), "does not match the pin")
        assertRejected(
            apk("two.apk", signers = listOf(release, other), schemes = Schemes(v3 = false)),
            "exactly one signer"
        )
        assertRejected(apk("unsigned.apk", signers = emptyList()), "does not verify")
        assertRejected(
            apk("v1.apk", schemes = Schemes(v1 = true, v2 = false, v3 = false)),
            "not signed with APK Signature Scheme v2 or v3"
        )
    }

    @Test
    fun packagingAc8RejectsDebuggableTestOnlyWrongPackageAndVersion() {
        assertRejected(apk("debuggable.apk", FixtureManifest(debuggable = true)), "APK is debuggable")
        assertRejected(apk("testonly.apk", FixtureManifest(testOnly = true)), "APK is testOnly")
        assertRejected(apk("foss.apk", FixtureManifest(packageName = "tv.telvy.foss")), "package is tv.telvy.foss")
        assertRejected(apk("code.apk", FixtureManifest(versionCode = 99)), "versionCode is 99, not 100")
        assertRejected(apk("name.apk", FixtureManifest(versionName = "0.1.1")), "versionName is 0.1.1, not 0.1.0")
        assertRejected(apk("noperm.apk", FixtureManifest(permissions = emptyList())), "REQUEST_INSTALL_PACKAGES")
    }

    @Test
    fun packagingAc8RejectsMalformedPinAndMissingApk() {
        val good = apk("good.apk")
        val (code, harness) = check(good, pin = "not-hex")
        assertEquals(1, code)
        assertContains(harness.stderr, "pin file must hold one line of 64 lower-case hex")
        val missing = check(File(temp.root, "missing.apk"))
        assertEquals(1, missing.first)
        assertFalse(missing.second.stdout.contains("OK"))
    }
}
