package tv.telvy.tools.release

import com.android.apksig.ApkVerifier
import com.android.apksig.apk.ApkFormatException
import com.android.apksig.apk.ApkUtils
import com.android.apksig.internal.apk.AndroidBinXmlParser
import com.android.apksig.util.DataSources
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path

/**
 * packaging AC-2/AC-8: the APK about to be published is `tv.telvy` at the expected versionName/versionCode, not
 * debuggable or testOnly, has the self-updater permission, and carries a valid v2/v3 signature by exactly one signer
 * whose certificate SHA-256 equals the committed pin. Prints only the APK path and the certificate SHA-256.
 */
internal class ApkCheck(private val env: ReleaseEnvironment) {
    fun run(args: List<String>) {
        val options = Options.parse(args, setOf("apk", "version", "expected-cert-file"))
        val apk = env.workingDir.resolve(options.required("apk"))
        val version = ReleaseVersion.parse(options.required("version"))
        val pin = readPin(env.workingDir.resolve(options.required("expected-cert-file")))
        env.stdout.println("check-apk: $apk")
        if (!Files.isRegularFile(apk)) fail("APK not found")
        val certificate = checkSignature(apk)
        if (certificate != pin) fail("signing certificate SHA-256 $certificate does not match the pin")
        checkManifest(readManifest(apk), version)
        env.stdout.println("Signing certificate SHA-256: $certificate")
        env.stdout.println("check-apk OK: $ExpectedPackage ${version.text} (versionCode ${version.versionCode})")
    }

    /** Returns the SHA-256 of the single signer's certificate. */
    private fun checkSignature(apk: Path): String {
        val result = try {
            ApkVerifier.Builder(apk.toFile()).build().verify()
        } catch (e: ApkFormatException) {
            fail("not a valid APK: ${e.message}")
        }
        if (!result.isVerified) fail("APK signature does not verify (unsigned or corrupt)")
        if (!result.isVerifiedUsingV2Scheme && !result.isVerifiedUsingV3Scheme) {
            fail("APK is not signed with APK Signature Scheme v2 or v3")
        }
        val signers = result.signerCertificates
        val schemeSigners = listOf(result.v2SchemeSigners.size, result.v3SchemeSigners.size)
        if (signers.size != 1 || schemeSigners.any { it > 1 }) fail("APK must have exactly one signer")
        return sha256(signers.single().encoded)
    }

    private fun readManifest(apk: Path): ByteBuffer = RandomAccessFile(apk.toFile(), "r").use { file ->
        try {
            ApkUtils.getAndroidManifest(DataSources.asDataSource(file))
        } catch (e: ApkFormatException) {
            fail("AndroidManifest.xml unreadable: ${e.message}")
        }
    }

    private fun checkManifest(manifest: ByteBuffer, version: ReleaseVersion) {
        val facts = ManifestFacts.read(manifest)
        when {
            facts.packageName != ExpectedPackage -> fail("package is ${facts.packageName}, not $ExpectedPackage")
            facts.versionCode != version.versionCode.toLong() ->
                fail("versionCode is ${facts.versionCode}, not ${version.versionCode}")
            facts.versionName != version.text -> fail("versionName is ${facts.versionName}, not ${version.text}")
            facts.debuggable -> fail("APK is debuggable")
            facts.testOnly -> fail("APK is testOnly")
            InstallPermission !in facts.permissions -> fail(
                "APK does not declare $InstallPermission (not the full flavor?)"
            )
        }
    }

    internal companion object {
        const val ExpectedPackage = "tv.telvy"
        const val InstallPermission = "android.permission.REQUEST_INSTALL_PACKAGES"
    }
}

/** The fields of a binary AndroidManifest.xml that [ApkCheck] needs. */
internal data class ManifestFacts(
    val packageName: String?,
    val versionCode: Long?,
    val versionName: String?,
    val debuggable: Boolean,
    val testOnly: Boolean,
    val permissions: Set<String>,
) {
    internal companion object {
        private const val AttrName = 0x01010003
        private const val AttrVersionName = 0x0101021c
        private const val AttrTestOnly = 0x01010272

        fun read(manifest: ByteBuffer): ManifestFacts {
            val packageName = ApkUtils.getPackageNameFromBinaryAndroidManifest(manifest.duplicate())
            val versionCode = ApkUtils.getLongVersionCodeFromBinaryAndroidManifest(manifest.duplicate())
            val debuggable = ApkUtils.getDebuggableFromBinaryAndroidManifest(manifest.duplicate())
            var versionName: String? = null
            var testOnly = false
            val permissions = mutableSetOf<String>()
            val parser = AndroidBinXmlParser(manifest.duplicate())
            while (parser.next() != AndroidBinXmlParser.EVENT_END_DOCUMENT) {
                val startElement = parser.eventType == AndroidBinXmlParser.EVENT_START_ELEMENT
                if (!startElement || parser.namespace.isNotEmpty()) continue
                val attributes = (0 until parser.attributeCount).associateBy(parser::getAttributeNameResourceId)
                when {
                    parser.depth == 1 && parser.name == "manifest" ->
                        versionName = attributes[AttrVersionName]?.let(parser::getAttributeStringValue)
                    parser.depth == 2 && parser.name == "application" ->
                        testOnly = attributes[AttrTestOnly]?.let(parser::getAttributeBooleanValue) == true
                    parser.depth == 2 && parser.name == "uses-permission" ->
                        attributes[AttrName]?.let { permissions += parser.getAttributeStringValue(it) }
                }
            }
            return ManifestFacts(packageName, versionCode, versionName, debuggable, testOnly, permissions)
        }
    }
}
