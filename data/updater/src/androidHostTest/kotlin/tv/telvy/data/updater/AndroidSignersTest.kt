package tv.telvy.data.updater

import android.app.Application
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import okio.Path.Companion.toPath
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSigningInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** AC-20: `SigningInfo` → signer set (updater spec §3.2) and SHA-256 over the DER bytes. */
@RunWith(RobolectricTestRunner::class)
class AndroidSignersTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    // Stand-ins for DER certificates; the mapping hashes Signature.toByteArray() verbatim.
    private val oldCert = Signature(byteArrayOf(0x30, 0x01, 0x01))
    private val currentCert = Signature(byteArrayOf(0x30, 0x02, 0x02))
    private val secondCert = Signature(byteArrayOf(0x30, 0x03, 0x03))

    private fun signingInfo(signers: List<Signature>, history: List<Signature>? = null): SigningInfo =
        SigningInfo().also {
            val shadow = Shadow.extract<ShadowSigningInfo>(it)
            shadow.setSignatures(signers.toTypedArray())
            history?.let { past -> shadow.setPastSigningCertificates(past.toTypedArray()) }
        }

    private fun packageInfo(name: String, code: Long, signing: SigningInfo?) = PackageInfo().apply {
        packageName = name
        longVersionCode = code
        signingInfo = signing
    }

    @Test
    fun ac20DerBytesAreHashedAsLowercaseHex() {
        // SHA-256 of the bytes 30 02 02, computed independently (`shasum -a 256`).
        assertEquals(
            setOf("6a33d4ab3807db5a46911b57f09bd7ab8e86bcc7fe2269374b6d3c9716966f75"),
            signingInfo(listOf(currentCert)).signerSha256(),
        )
    }

    @Test
    fun ac20SingleSignerWithRotationHistoryUsesOnlyTheCurrentCertificate() {
        val info = signingInfo(signers = listOf(currentCert), history = listOf(oldCert, currentCert))
        assertEquals(setOf(sha256Hex(currentCert.toByteArray())), info.signerSha256())
    }

    @Test
    fun ac20MultipleSignersUseAllApkContentsSigners() {
        val info = signingInfo(signers = listOf(currentCert, secondCert))
        assertEquals(setOf(currentCert, secondCert).map { sha256Hex(it.toByteArray()) }.toSet(), info.signerSha256())
    }

    @Test
    fun ac20ArchiveWithoutSigningInfoFailsClosed() {
        assertNull(packageInfo("tv.telvy", 13, signing = null).toArchiveInfo())
        assertNull(AndroidArchiveInspector(app).inspect("/nonexistent/update-1.3.0.apk".toPath()))
    }

    @Test
    fun ac20ArchiveInspectorReadsPackageArchiveInfo() {
        val path = "/data/updates/update-1.3.0.apk"
        val info = packageInfo("tv.telvy", 13, signingInfo(listOf(currentCert), listOf(oldCert, currentCert)))
        shadowOf(app.packageManager).setPackageArchiveInfo(path, info)
        assertEquals(
            ArchiveInspector.ArchiveInfo("tv.telvy", 13, setOf(sha256Hex(currentCert.toByteArray()))),
            AndroidArchiveInspector(app).inspect(path.toPath()),
        )
    }

    @Test
    fun ac20InstalledAppUsesTheSameSignerRule() {
        val installed = packageInfo(app.packageName, 12, signingInfo(listOf(currentCert, secondCert))).apply {
            versionName = "1.2.0"
        }
        shadowOf(app.packageManager).installPackage(installed)
        val installedApp = AndroidInstalledApp(app)
        assertEquals(AppVersion(1, 2, 0), installedApp.version)
        assertEquals(12L, installedApp.versionCode)
        assertEquals(app.packageName, installedApp.packageName)
        val expected = setOf(currentCert, secondCert).map { sha256Hex(it.toByteArray()) }.toSet()
        assertEquals(expected, installedApp.signingCertSha256())
    }
}
