package tv.telvy.data.updater

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.SigningInfo
import android.os.Build
import okio.ByteString.Companion.toByteString

/**
 * Signer set per updater spec §3.2: `apkContentsSigners` if [SigningInfo.hasMultipleSigners], otherwise only the
 * current certificate `signingCertificateHistory.last()` (rotation history is ignored). Each certificate is the
 * lowercase hex SHA-256 of its DER encoding ([android.content.pm.Signature.toByteArray]). Null → fail closed.
 */
internal fun SigningInfo.signerSha256(): Set<String> {
    val signers = if (hasMultipleSigners()) {
        apkContentsSigners.orEmpty().toList()
    } else {
        listOfNotNull(signingCertificateHistory?.lastOrNull())
    }
    return signers.mapTo(LinkedHashSet()) { it.toByteArray().toByteString().sha256().hex() }
}

/** Null when [PackageInfo.signingInfo] is missing (unsigned / unparsable archive) or the signer set is empty. */
internal fun PackageInfo.signerSha256OrNull(): Set<String>? = signingInfo?.signerSha256()?.takeIf { it.isNotEmpty() }

internal fun PackageManager.signedPackageInfo(packageName: String): PackageInfo =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(SigningCertificatesFlag))
    } else {
        @Suppress("DEPRECATION")
        getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    }

// The int overload delegates to the PackageInfoFlags one on API 33+ and is the one Robolectric shadows (AC-20).
@Suppress("DEPRECATION")
internal fun PackageManager.signedArchiveInfo(path: String): PackageInfo? =
    getPackageArchiveInfo(path, PackageManager.GET_SIGNING_CERTIFICATES)

private const val SigningCertificatesFlag: Long = PackageManager.GET_SIGNING_CERTIFICATES.toLong()
