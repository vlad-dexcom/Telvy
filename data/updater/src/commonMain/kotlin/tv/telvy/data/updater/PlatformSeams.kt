package tv.telvy.data.updater

import okio.Path
import tv.telvy.core.common.AppResult

/** The running app. */
public interface InstalledApp {
    /** From the installed versionName; null (e.g. "dev") → NotConfigured. */
    public val version: AppVersion?

    /** Android: PackageInfo.longVersionCode; Desktop: null. */
    public val versionCode: Long?

    /** Android: context.packageName; Desktop: null. */
    public val packageName: String?

    /** Android: SHA-256 (lowercase hex) of the installed app's signing certificates; Desktop: empty. */
    public fun signingCertSha256(): Set<String>
}

/** Android: getPackageArchiveInfo(GET_SIGNING_CERTIFICATES). */
public interface ArchiveInspector {
    /** Null when unparsable or signingInfo == null → fail closed (CertificateMismatch). */
    public fun inspect(file: Path): ArchiveInfo?

    public data class ArchiveInfo(val packageName: String, val versionCode: Long, val signingCertSha256: Set<String>)
}

/** Desktop OS code-signing check; Android binds one that returns NotApplicable. */
public interface OsSignatureVerifier {
    public suspend fun verify(file: Path, artifact: UpdateManifest.Artifact): OsSignatureResult
}

public enum class OsSignatureResult { Verified, Invalid, NotAvailable, NotApplicable }

/** Android PackageInstaller / Desktop hand-off to the OS installer. */
public interface PackageInstallerGateway {
    /**
     * Must re-hash [file] while consuming it and abort if it no longer equals [sha256]. Failure mapping:
     * [tv.telvy.core.common.AppError.Security] → HashMismatch, [tv.telvy.core.common.AppError.Storage] →
     * InsufficientStorage, [tv.telvy.core.common.AppError.Unavailable] → InstallerUnavailable, others → InstallFailed.
     */
    public suspend fun install(file: Path, sha256: String, artifact: UpdateManifest.Artifact): AppResult<Unit>

    /** Android: `canRequestPackageInstalls()`; false → NeedsInstallPermission. */
    public fun canInstall(): Boolean = true

    /** Android: opens "Install unknown apps" for this package; false when unavailable. */
    public fun openInstallPermissionSettings(): Boolean = false
}

/** Picks the single artifact for this platform; null when missing or ambiguous → NoArtifactForPlatform. */
public fun interface ArtifactSelector {
    public fun select(artifacts: List<UpdateManifest.Artifact>): UpdateManifest.Artifact?
}

/** Android `full`: exactly one ANDROID apk entry. */
internal object AndroidArtifactSelector : ArtifactSelector {
    override fun select(artifacts: List<UpdateManifest.Artifact>): UpdateManifest.Artifact? =
        artifacts.singleOrNull { it.platform == UpdateManifest.Platform.ANDROID && it.kind == "apk" }
}
