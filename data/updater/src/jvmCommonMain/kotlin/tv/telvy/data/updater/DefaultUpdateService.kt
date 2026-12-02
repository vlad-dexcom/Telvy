package tv.telvy.data.updater

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.URLProtocol
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray
import okio.FileSystem
import okio.HashingSink
import okio.Path
import okio.buffer
import okio.use
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.settings.Settings
import java.util.Locale
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours

/**
 * The verification chain V1–V7 of the updater spec §1. Every step must pass before the next starts; any failure
 * deletes the downloaded file. The production constructor always uses [UpdateEndpoints] and [UpdateTrust.PUBLIC_KEYS];
 * the internal one exists for tests and the manual AC-23 run with a locally signed test manifest.
 */
@Suppress("TooManyFunctions", "LongParameterList") // One function per chain step; the seams of spec §3.2.
public class DefaultUpdateService internal constructor(
    // Lazy: composing the app resolves the service, but must not create the HttpClient (app-shells AC-11).
    private val httpClientProvider: Lazy<HttpClient>,
    private val settingsProvider: Lazy<Settings>,
    private val installedApp: InstalledApp,
    private val archiveInspector: ArchiveInspector,
    private val osSignatureVerifier: OsSignatureVerifier,
    private val installer: PackageInstallerGateway,
    private val selector: ArtifactSelector,
    private val downloadDir: Path,
    private val clock: Clock,
    private val dispatchers: DispatcherProvider,
    private val publicKeys: List<ByteArray>,
    private val location: ManifestLocation,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
    private val freeSpace: (Path) -> Long = ::usableSpace,
    private val language: () -> String = { Locale.getDefault().language },
    /** Creates the download directory right before a download (Desktop: POSIX rwx------). */
    private val createDownloadDir: (Path) -> Unit = { fileSystem.createDirectories(it) },
) : UpdateService {
    @Suppress("LongParameterList") // Seams fixed by the spec (§3.2).
    public constructor(
        httpClient: HttpClient,
        settings: Settings,
        installedApp: InstalledApp,
        archiveInspector: ArchiveInspector,
        osSignatureVerifier: OsSignatureVerifier,
        installer: PackageInstallerGateway,
        selector: ArtifactSelector,
        downloadDir: Path,
        clock: Clock,
        dispatchers: DispatcherProvider,
    ) : this(
        httpClientProvider = lazyOf(httpClient),
        settingsProvider = lazyOf(settings),
        installedApp = installedApp,
        archiveInspector = archiveInspector,
        osSignatureVerifier = osSignatureVerifier,
        installer = installer,
        selector = selector,
        downloadDir = downloadDir,
        clock = clock,
        dispatchers = dispatchers,
        publicKeys = decodePublicKeys(UpdateTrust.PUBLIC_KEYS),
        location = ManifestLocation.Production,
    )

    internal val httpClient: HttpClient get() = httpClientProvider.value
    private val settings: Settings get() = settingsProvider.value

    private val mutableState = MutableStateFlow(if (isConfigured()) UpdateState.Idle else UpdateState.NotConfigured)
    override val state: StateFlow<UpdateState> = mutableState.asStateFlow()

    private val busy = Mutex()

    /** Release found by the last successful check (state Available). */
    @Volatile
    private var pending: Pending? = null

    /** Verified file (state ReadyToInstall / NeedsInstallPermission). */
    @Volatile
    private var ready: Ready? = null

    /** The running check, download or install ([cancel] stops it). */
    @Volatile
    private var activeJob: Job? = null

    private fun isConfigured(): Boolean = publicKeys.isNotEmpty() && installedApp.version != null

    @Suppress("ReturnCount")
    override suspend fun check(userInitiated: Boolean) {
        if (!busy.tryLock()) return
        try {
            // Every startup (check(false) runs once per app start), independent of AutoCheck and the interval (AC-16).
            withContext(dispatchers.io) { cleanupDownloads() }
            if (!isConfigured()) {
                mutableState.value = UpdateState.NotConfigured
                return
            }
            if (!userInitiated && !isAutoCheckDue()) return
            pending = null
            ready = null
            mutableState.value = UpdateState.Checking
            runCancellable(onCancelled = { mutableState.value = UpdateState.Idle }) {
                mutableState.value = attempt("check") {
                    settings.set(UpdateSettings.LastCheckEpochSeconds, clock.now().epochSeconds.toString())
                    runCheck(userInitiated)
                } ?: fail(UpdateError.Network)
            }
        } finally {
            busy.unlock()
        }
    }

    /**
     * Runs [block] as a job that [cancel] can stop. When it is cancelled — by [cancel] or because the caller (e.g. a
     * screen's ViewModel) went away — [onCancelled] restores a usable state under [NonCancellable], so the singleton
     * service never stays in Checking/Downloading/Verifying/Installing with a partial file (spec §3.1 `cancel()`).
     */
    private suspend fun runCancellable(onCancelled: suspend () -> Unit, block: suspend () -> Unit) {
        try {
            coroutineScope {
                val job = launch { block() }
                activeJob = job
                job.join()
                if (job.isCancelled) withContext(NonCancellable) { onCancelled() }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) { onCancelled() }
            throw e
        } finally {
            activeJob = null
        }
    }

    @Suppress("ReturnCount")
    private suspend fun isAutoCheckDue(): Boolean {
        if (!settings.get(UpdateSettings.AutoCheck)) return false
        val last = settings.get(UpdateSettings.LastCheckEpochSeconds).toLongOrNull() ?: return true
        val now = clock.now().epochSeconds
        // A clock that went backwards does not suppress checks forever.
        return now < last || now - last >= AutoCheckInterval.inWholeSeconds
    }

    @Suppress("ReturnCount", "CyclomaticComplexMethod") // V1–V4 in order, one early return per failure.
    private suspend fun runCheck(userInitiated: Boolean): UpdateState {
        // V1
        val manifestBytes = when (val r = fetchCapped(location.manifestUrl, ManifestVerifier.MAX_MANIFEST_BYTES)) {
            is Fetched.Bytes -> r.bytes
            is Fetched.Error -> return fail(r.error)
        }
        val signature = when (val r = fetchCapped(location.signatureUrl, ManifestVerifier.MAX_SIGNATURE_BYTES)) {
            is Fetched.Bytes -> r.bytes
            is Fetched.Error -> return fail(r.error)
        }
        // V2 + V3
        val manifest = when (val r = verifyManifest(manifestBytes, signature, publicKeys)) {
            is VerifyResult.Valid -> r.manifest
            is VerifyResult.Invalid -> return fail(r.error)
        }
        val version = checkNotNull(AppVersion.parse(manifest.version))
        val highest = AppVersion.parse(settings.get(UpdateSettings.HighestSeenVersion))
        if (highest != null && version < highest) return fail(UpdateError.ManifestRollback)
        if (highest == null || version > highest) settings.set(UpdateSettings.HighestSeenVersion, version.toString())
        // V4
        val artifact = withContext(dispatchers.io) { selector.select(manifest.artifacts) }
            ?: return fail(UpdateError.NoArtifactForPlatform)
        val installed = installedApp.version ?: return UpdateState.NotConfigured
        val newer = if (artifact.kind == ApkKind) {
            val installedCode = installedApp.versionCode ?: return UpdateState.NotConfigured
            checkNotNull(artifact.versionCode) > installedCode
        } else {
            version > installed
        }
        if (!newer) return UpdateState.UpToDate(installed)
        val release = ReleaseInfo(version, manifest.localizedNotes(), artifact.size)
        if (!userInitiated && settings.get(UpdateSettings.SkippedVersion) == version.toString()) return UpdateState.Idle
        pending = Pending(release, artifact)
        return UpdateState.Available(release, fromAutoCheck = !userInitiated)
    }

    private fun UpdateManifest.localizedNotes(): String = notes[language()] ?: notes.getValue("en")

    @Suppress("ReturnCount")
    override suspend fun download() {
        val target = pending ?: return
        if (mutableState.value !is UpdateState.Available) return
        if (!busy.tryLock()) return
        try {
            val restore: suspend () -> Unit = {
                withContext(dispatchers.io) { deleteDownloadsQuietly() }
                ready = null
                pending = target
                mutableState.value = UpdateState.Available(target.release)
            }
            runCancellable(onCancelled = restore) { downloadAndVerify(target) }
        } finally {
            busy.unlock()
        }
    }

    /** V5–V6. Any failure, including an unexpected exception, ends in Failed and deletes the downloads. */
    private suspend fun downloadAndVerify(target: Pending) {
        guard("download", UpdateError.Network) { verifiedDownload(target) }?.let { failAndDelete(it) }
    }

    /** Returns the error that stops the chain, or null once the file is ReadyToInstall. */
    @Suppress("ReturnCount")
    private suspend fun verifiedDownload(target: Pending): UpdateError? {
        val (release, artifact) = target
        // A storage that cannot be prepared (e.g. StatFs or the directory throwing) fails before any request.
        guard("storage", UpdateError.InsufficientStorage) {
            withContext(dispatchers.io) {
                deleteDownloads()
                createDownloadDir(downloadDir)
                val enough = freeSpace(downloadDir) >= artifact.size + StorageReserveBytes
                if (enough) null else UpdateError.InsufficientStorage
            }
        }?.let { return it }
        mutableState.value = UpdateState.Downloading(release, 0)
        val part = downloadDir / "${fileName(release.version, artifact)}$PartSuffix"
        val file = downloadDir / fileName(release.version, artifact)
        // V5
        guard("download", UpdateError.Network) {
            withContext(dispatchers.io) { downloadTo(part, release, artifact) }
        }?.let { return it }
        guard("storage", UpdateError.InsufficientStorage) {
            withContext(dispatchers.io) { fileSystem.atomicMove(part, file) }
            null
        }?.let { return it }
        mutableState.value = UpdateState.Verifying(release)
        // V6: an inspector or OS verifier that throws fails closed like an unreadable or invalid file.
        if (artifact.kind == ApkKind) {
            guard("inspection", UpdateError.CertificateMismatch) {
                archiveError(withContext(dispatchers.io) { archiveInspector.inspect(file) }, artifact)
            }?.let { return it }
        }
        val osResult = attempt("OS signature check") { osSignatureVerifier.verify(file, artifact) }
        val osSignature = when (osResult ?: OsSignatureResult.Invalid) {
            OsSignatureResult.Invalid -> return UpdateError.OsSignatureInvalid
            OsSignatureResult.Verified -> OsSignatureStatus.Verified
            OsSignatureResult.NotAvailable -> OsSignatureStatus.NotAvailable
            OsSignatureResult.NotApplicable -> OsSignatureStatus.NotApplicable
        }
        pending = null
        ready = Ready(release, artifact, file, osSignature)
        mutableState.value = UpdateState.ReadyToInstall(release, osSignature)
        return null
    }

    /** Streams the artifact into [part] through SHA-256, reading at most size + 1 bytes. */
    private suspend fun downloadTo(part: Path, release: ReleaseInfo, artifact: UpdateManifest.Artifact): UpdateError? =
        httpClient.prepareGet(artifact.url) {
            timeout { requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS }
        }.execute { response ->
            responseError(response)?.let { return@execute it }
            val channel = response.bodyAsChannel()
            val hashing = HashingSink.sha256(fileSystem.sink(part))
            val total = hashing.buffer().use { sink -> copyCapped(channel, sink, release, artifact.size) }
            when {
                total != artifact.size -> UpdateError.SizeMismatch
                hashing.hash.hex() != artifact.sha256 -> UpdateError.HashMismatch
                else -> null
            }
        }

    private suspend fun copyCapped(
        channel: ByteReadChannel,
        sink: okio.BufferedSink,
        release: ReleaseInfo,
        size: Long,
    ): Long {
        val buffer = ByteArray(CopyBufferBytes)
        var total = 0L
        while (total <= size) {
            val limit = minOf(buffer.size.toLong(), size + 1 - total).toInt()
            val read = channel.readAvailable(buffer, 0, limit)
            if (read == -1) break
            sink.write(buffer, 0, read)
            total += read
            if (total <= size) mutableState.value = UpdateState.Downloading(release, total)
        }
        return total
    }

    @Suppress("ReturnCount")
    private fun archiveError(archive: ArchiveInspector.ArchiveInfo?, artifact: UpdateManifest.Artifact): UpdateError? {
        if (archive == null) return UpdateError.CertificateMismatch
        if (archive.packageName != artifact.packageName || archive.packageName != installedApp.packageName) {
            return UpdateError.PackageMismatch
        }
        val installedCode = installedApp.versionCode ?: return UpdateError.Downgrade
        if (archive.versionCode != artifact.versionCode || archive.versionCode <= installedCode) {
            return UpdateError.Downgrade
        }
        val manifestCerts = artifact.signingCertSha256.orEmpty().toSet()
        val installedCerts = installedApp.signingCertSha256()
        val archiveCerts = archive.signingCertSha256
        if (archiveCerts.isEmpty() || archiveCerts != installedCerts || archiveCerts != manifestCerts) {
            return UpdateError.CertificateMismatch
        }
        return null
    }

    @Suppress("ReturnCount")
    override suspend fun install() {
        val target = ready ?: return
        val current = mutableState.value
        if (current !is UpdateState.ReadyToInstall && current != UpdateState.NeedsInstallPermission) return
        if (!busy.tryLock()) return
        try {
            val canInstall = attempt("install") { installer.canInstall() }
            if (canInstall == null) {
                ready = null
                failAndDelete(UpdateError.InstallFailed)
                return
            }
            if (!canInstall) {
                mutableState.value = UpdateState.NeedsInstallPermission
                return
            }
            // Android: the system confirmation follows; Desktop: Installing only once the OS installer runs.
            if (target.artifact.kind == ApkKind) mutableState.value = UpdateState.Installing
            // V7: the gateway re-hashes the file while consuming it (TOCTOU, AC-17). If the caller goes away before the
            // installer reports, the verified file stays and Install can be pressed again.
            val restore: suspend () -> Unit = {
                mutableState.value = UpdateState.ReadyToInstall(target.release, target.osSignature)
            }
            runCancellable(onCancelled = restore) {
                val error = guard("install", UpdateError.InstallFailed) {
                    when (val result = installer.install(target.file, target.artifact.sha256, target.artifact)) {
                        is AppResult.Success -> null
                        is AppResult.Failure -> result.error.toUpdateError()
                    }
                }
                if (error == null) {
                    mutableState.value = UpdateState.Installing
                } else {
                    ready = null
                    failAndDelete(error)
                }
            }
        } finally {
            busy.unlock()
        }
    }

    override fun cancel() {
        activeJob?.cancel()
    }

    override suspend fun skip(version: AppVersion) {
        settings.set(UpdateSettings.SkippedVersion, version.toString())
        val current = mutableState.value
        if (current is UpdateState.Available && current.fromAutoCheck && current.release.version == version) {
            mutableState.compareAndSet(current, UpdateState.Idle)
        }
    }

    override fun openInstallPermissionSettings(): Boolean = installer.openInstallPermissionSettings()

    private suspend fun fetchCapped(url: String, cap: Int): Fetched = try {
        httpClient.prepareGet(url).execute { response ->
            responseError(response)?.let { return@execute Fetched.Error(it) }
            val bytes = response.bodyAsChannel().readBuffer(cap + 1L).readByteArray()
            if (bytes.size > cap) Fetched.Error(UpdateError.ManifestTooLarge) else Fetched.Bytes(bytes)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        // Includes CleartextRequestException (redirect to http://, AC-9).
        Log.w(Tag) { "Update check failed: ${e::class.simpleName}" }
        Fetched.Error(UpdateError.Network)
    }

    /** The final URL (after redirects) must be https on an allow-listed host (AC-9). */
    private fun responseError(response: HttpResponse): UpdateError? {
        val url = response.call.request.url
        return when {
            url.protocol != URLProtocol.HTTPS || url.host !in UpdateEndpoints.ALLOWED_HOSTS -> UpdateError.UntrustedHost
            !response.status.isSuccess() -> UpdateError.Network
            else -> null
        }
    }

    private fun fail(error: UpdateError): UpdateState {
        // Security failures at Warn, without manifest contents or URLs (AC-36).
        Log.w(Tag) { "Update rejected: ${error.name}" }
        return UpdateState.Failed(error)
    }

    private suspend fun failAndDelete(error: UpdateError) {
        withContext(NonCancellable + dispatchers.io) { deleteDownloadsQuietly() }
        pending = null
        mutableState.value = fail(error)
    }

    /**
     * Runs [block]; an unexpected exception (never a cancellation) becomes [error]. Logged by type only: messages may
     * contain paths or URLs (AC-36).
     */
    private suspend fun guard(step: String, error: UpdateError, block: suspend () -> UpdateError?): UpdateError? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Log.w(Tag) { "Update $step failed: ${e::class.simpleName}" }
            error
        }

    /** Like [guard] for a step that returns a value: null after an unexpected exception. */
    private suspend fun <T : Any> attempt(step: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        Log.w(Tag) { "Update $step failed: ${e::class.simpleName}" }
        null
    }

    private fun deleteDownloads() {
        if (!fileSystem.exists(downloadDir)) return
        fileSystem.list(downloadDir).forEach { fileSystem.delete(it) }
    }

    /**
     * For failure and cancel paths, which must not throw. A file left behind is never installed (`ready` is null) and
     * the next start or download deletes it.
     */
    private fun deleteDownloadsQuietly() {
        try {
            deleteDownloads()
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Log.w(Tag) { "Update cleanup failed: ${e::class.simpleName}" }
        }
    }

    /** Startup cleanup (AC-16): partial files and files for versions ≤ installed. Best effort: never blocks a check. */
    private fun cleanupDownloads() {
        try {
            if (!fileSystem.exists(downloadDir)) return
            val installed = installedApp.version
            fileSystem.list(downloadDir).forEach { path ->
                val version = DownloadName.matchEntire(path.name)?.groupValues?.get(1)?.let(AppVersion::parse)
                val obsolete = version == null || installed == null || version <= installed
                if (path.name.endsWith(PartSuffix) || obsolete) fileSystem.delete(path)
            }
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Log.w(Tag) { "Update cleanup failed: ${e::class.simpleName}" }
        }
    }

    private data class Pending(val release: ReleaseInfo, val artifact: UpdateManifest.Artifact)

    private data class Ready(
        val release: ReleaseInfo,
        val artifact: UpdateManifest.Artifact,
        val file: Path,
        val osSignature: OsSignatureStatus,
    )

    private sealed interface Fetched {
        class Bytes(val bytes: ByteArray) : Fetched

        data class Error(val error: UpdateError) : Fetched
    }

    internal companion object {
        val AutoCheckInterval = 24.hours
        const val StorageReserveBytes: Long = 16L * 1024 * 1024
        const val ApkKind = "apk"
        const val PartSuffix = ".part"
        private const val CopyBufferBytes = 64 * 1024
        private const val Tag = "Updater"
        private val DownloadName = Regex("""update-(\d+\.\d+\.\d+)\.[a-z]+(\.part)?""")

        fun fileName(version: AppVersion, artifact: UpdateManifest.Artifact): String =
            "update-$version.${artifact.kind}"
    }
}

internal fun AppError.toUpdateError(): UpdateError = when (this) {
    is AppError.Security -> UpdateError.HashMismatch
    is AppError.Storage -> UpdateError.InsufficientStorage
    is AppError.Unavailable -> UpdateError.InstallerUnavailable
    else -> UpdateError.InstallFailed
}
