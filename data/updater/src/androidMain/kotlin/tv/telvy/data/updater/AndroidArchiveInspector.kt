package tv.telvy.data.updater

import android.content.Context
import android.content.pm.PackageInfo
import okio.Path

/** V6: reads the downloaded APK with `getPackageArchiveInfo(GET_SIGNING_CERTIFICATES)` (updater spec §3.2). */
internal class AndroidArchiveInspector(private val context: Context) : ArchiveInspector {
    override fun inspect(file: Path): ArchiveInspector.ArchiveInfo? =
        context.packageManager.signedArchiveInfo(file.toString())?.toArchiveInfo()
}

/** Null (fail closed → CertificateMismatch) when the archive has no signing info. */
internal fun PackageInfo.toArchiveInfo(): ArchiveInspector.ArchiveInfo? = signerSha256OrNull()?.let { signers ->
    ArchiveInspector.ArchiveInfo(packageName = packageName, versionCode = longVersionCode, signingCertSha256 = signers)
}
