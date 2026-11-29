package tv.telvy.data.updater

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

public data class ReleaseInfo(
    val version: AppVersion,
    /** Plain text for the current locale (en fallback), at most 4000 chars; never rendered as markup. */
    val notes: String,
    /** Artifact size for this platform. */
    val sizeBytes: Long,
)

public sealed interface UpdateState {
    /** No embedded public key, or unknown installed version (dev build), or the `foss` flavor. */
    public data object NotConfigured : UpdateState

    public data object Idle : UpdateState

    public data object Checking : UpdateState

    public data class UpToDate(val installed: AppVersion) : UpdateState

    /** [fromAutoCheck]: found by the startup auto-check (shown by the banner) rather than a manual check. */
    public data class Available(val release: ReleaseInfo, val fromAutoCheck: Boolean = false) : UpdateState

    public data class Downloading(val release: ReleaseInfo, val bytesRead: Long) : UpdateState

    public data class Verifying(val release: ReleaseInfo) : UpdateState

    public data class ReadyToInstall(val release: ReleaseInfo, val osSignature: OsSignatureStatus) : UpdateState

    /** Android "Install unknown apps" is not granted for Telvy. */
    public data object NeedsInstallPermission : UpdateState

    /** Android: system confirmation shown. Desktop: only after the OS installer was started (the shell then exits). */
    public data object Installing : UpdateState

    public data class Failed(val error: UpdateError) : UpdateState
}

/** Desktop only; always NotApplicable on Android (the APK certificate check is mandatory there). */
public enum class OsSignatureStatus { Verified, NotAvailable, NotApplicable }

public enum class UpdateError {
    Network,
    UntrustedHost,
    ManifestTooLarge,
    SignatureInvalid,
    ManifestMalformed,
    UnsupportedSchema,
    ManifestRollback,
    NoArtifactForPlatform,
    Downgrade,
    SizeMismatch,
    HashMismatch,
    PackageMismatch,
    CertificateMismatch,
    OsSignatureInvalid,
    InsufficientStorage,
    InstallFailed,
    InstallerUnavailable,
}

public interface UpdateService {
    public val state: StateFlow<UpdateState>

    /** V1–V4. [userInitiated] = false is the startup auto-check (respects interval, setting and skipped version). */
    public suspend fun check(userInitiated: Boolean)

    /** V5–V6 for the release in state Available; cancellable (deletes the partial file). */
    public suspend fun download()

    /** V7 for ReadyToInstall. Desktop: returns after the installer was started; the shell then exits. */
    public suspend fun install()

    public fun cancel()

    /** Persists "skip this version" for the banner (manual check still shows it). */
    public suspend fun skip(version: AppVersion)

    /** Android: opens "Install unknown apps" for Telvy; false → show manual instructions. */
    public fun openInstallPermissionSettings(): Boolean

    public companion object {
        /** foss: the state stays [UpdateState.NotConfigured] forever and every call is a no-op. */
        public val Disabled: UpdateService = DisabledUpdateService
    }
}

private object DisabledUpdateService : UpdateService {
    private val notConfigured = MutableStateFlow<UpdateState>(UpdateState.NotConfigured).asStateFlow()

    override val state: StateFlow<UpdateState> get() = notConfigured

    override suspend fun check(userInitiated: Boolean): Unit = Unit

    override suspend fun download(): Unit = Unit

    override suspend fun install(): Unit = Unit

    override fun cancel(): Unit = Unit

    override suspend fun skip(version: AppVersion): Unit = Unit

    override fun openInstallPermissionSettings(): Boolean = false
}
