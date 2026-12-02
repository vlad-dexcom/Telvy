package tv.telvy.data.updater

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.core.settings.SettingKey
import tv.telvy.core.settings.Settings
import tv.telvy.core.testing.FakeClock
import java.nio.file.Files
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.io.encoding.Base64
import kotlin.time.Instant

/** Throw-away Ed25519 key pair generated at test time (never a real key). */
internal class TestKey {
    private val private = Ed25519PrivateKeyParameters(SecureRandom())
    val publicKey: ByteArray = private.generatePublicKey().encoded

    fun sign(message: ByteArray): ByteArray = Ed25519Signer().run {
        init(true, private)
        update(message, 0, message.size)
        generateSignature()
    }

    /** Signature file over DOMAIN || [manifest], Base64 + '\n'. */
    fun signatureFile(manifest: ByteArray, domain: Boolean = true): ByteArray {
        val message = if (domain) UpdateTrust.DOMAIN.encodeToByteArray() + manifest else manifest
        return (Base64.Default.encode(sign(message)) + "\n").encodeToByteArray()
    }
}

internal fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance(
    "SHA-256"
).digest(bytes).toByteString().hex()

internal val InstalledCert = "a".repeat(64)
internal val OtherCert = "b".repeat(64)

internal fun artifactUrl(version: String, name: String) = "${UpdateEndpoints.ARTIFACT_URL_PREFIX}v$version/$name"

internal fun apkArtifact(
    version: String = "1.3.0",
    body: ByteArray = ApkBody,
    versionCode: Long = 13,
    certs: List<String> = listOf(InstalledCert),
) = UpdateManifest.Artifact(
    platform = UpdateManifest.Platform.ANDROID,
    kind = "apk",
    arch = "universal",
    url = artifactUrl(version, "telvy-$version.apk"),
    size = body.size.toLong(),
    sha256 = sha256Hex(body),
    packageName = "tv.telvy",
    versionCode = versionCode,
    signingCertSha256 = certs,
)

internal fun dmgArtifact(version: String = "1.3.0", body: ByteArray = DmgBody) = UpdateManifest.Artifact(
    platform = UpdateManifest.Platform.MACOS,
    kind = "dmg",
    arch = "arm64",
    url = artifactUrl(version, "Telvy-$version.dmg"),
    size = body.size.toLong(),
    sha256 = sha256Hex(body),
)

internal val ApkBody: ByteArray = ByteArray(200_000) { (it % 251).toByte() }
internal val DmgBody: ByteArray = ByteArray(150_000) { (it % 241).toByte() }

internal fun manifest(
    version: String = "1.3.0",
    artifacts: List<UpdateManifest.Artifact> = listOf(apkArtifact(version), dmgArtifact(version)),
    notes: Map<String, String> = mapOf("en" to "Bug fixes", "ru" to "Исправления"),
) = UpdateManifest(1, version, "2026-11-29T00:00:00Z", notes, artifacts)

internal fun UpdateManifest.bytes(): ByteArray = ManifestJson.encodeToString(UpdateManifest.serializer(), this)
    .encodeToByteArray()

internal class InMemorySettings : Settings {
    private val values = MutableStateFlow<Map<String, Any?>>(emptyMap())

    @Suppress("UNCHECKED_CAST")
    override fun <T> observe(key: SettingKey<T>): Flow<T> = values.map { (it[key.name] ?: key.default) as T }

    @Suppress("UNCHECKED_CAST")
    override suspend fun <T> get(key: SettingKey<T>): T = (values.value[key.name] ?: key.default) as T

    override suspend fun <T> set(key: SettingKey<T>, value: T) {
        values.value += key.name to value
    }

    override suspend fun reset(key: SettingKey<*>) {
        values.value -= key.name
    }
}

/** Records every call of the platform seams in order (AC-18). */
internal class CallLog {
    val calls = mutableListOf<String>()

    fun add(call: String) = synchronized(calls) { calls += call }
}

internal class FakeInstalledApp(
    override val version: AppVersion? = AppVersion(1, 2, 0),
    override val versionCode: Long? = 12,
    override val packageName: String? = "tv.telvy",
    private val certs: Set<String> = setOf(InstalledCert),
) : InstalledApp {
    override fun signingCertSha256(): Set<String> = certs
}

internal class FakeArchiveInspector(
    private val log: CallLog,
    var info: ArchiveInspector.ArchiveInfo? = ArchiveInspector.ArchiveInfo("tv.telvy", 13, setOf(InstalledCert)),
) : ArchiveInspector {
    /** When set, inspect() throws it. */
    var failure: Exception? = null

    override fun inspect(file: Path): ArchiveInspector.ArchiveInfo? {
        log.add("inspect")
        failure?.let { throw it }
        return info
    }
}

internal class FakeOsVerifier(
    private val log: CallLog,
    var result: OsSignatureResult = OsSignatureResult.NotApplicable,
) : OsSignatureVerifier {
    /** When set, verify() suspends on it (after completing [entered]). */
    var gate: Gate? = null

    /** When set, verify() throws it. */
    var failure: Exception? = null

    override suspend fun verify(file: Path, artifact: UpdateManifest.Artifact): OsSignatureResult {
        log.add("osVerify")
        gate?.pass()
        failure?.let { throw it }
        return result
    }
}

/** Re-hashes like a real gateway, so a modified file fails (AC-17). */
internal class FakeInstaller(private val log: CallLog, var canInstall: Boolean = true) : PackageInstallerGateway {
    var installed: Path? = null

    /** When set, install() suspends on it (after completing [entered]), like waiting for the system confirmation. */
    var gate: Gate? = null

    /** When set, install() throws it. */
    var failure: Exception? = null

    /** When set, canInstall() throws it. */
    var canInstallFailure: Exception? = null

    override suspend fun install(file: Path, sha256: String, artifact: UpdateManifest.Artifact): AppResult<Unit> {
        log.add("install")
        gate?.pass()
        failure?.let { throw it }
        if (sha256Hex(Files.readAllBytes(file.toNioPath())) != sha256) {
            return AppResult.Failure(AppError.Security("HashMismatch"))
        }
        installed = file
        return AppResult.Success(Unit)
    }

    override fun canInstall(): Boolean {
        canInstallFailure?.let { throw it }
        return canInstall
    }

    override fun openInstallPermissionSettings(): Boolean = true
}

/** A suspension point a test can observe ([entered]) and release ([open]). */
internal class Gate {
    val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
    val open = kotlinx.coroutines.CompletableDeferred<Unit>()

    suspend fun pass() {
        entered.complete(Unit)
        open.await()
    }
}

internal class RecordingSelector(private val log: CallLog, private val delegate: ArtifactSelector) : ArtifactSelector {
    override fun select(artifacts: List<UpdateManifest.Artifact>): UpdateManifest.Artifact? {
        log.add("select")
        return delegate.select(artifacts)
    }
}

internal val MacArmSelector = ArtifactSelector { artifacts ->
    artifacts.singleOrNull { it.platform == UpdateManifest.Platform.MACOS && it.kind == "dmg" && it.arch == "arm64" }
}

internal object TestDispatchers : DispatcherProvider {
    override val main: CoroutineDispatcher get() = Dispatchers.Unconfined
    override val io: CoroutineDispatcher get() = Dispatchers.IO
    override val default: CoroutineDispatcher get() = Dispatchers.Default
}

internal typealias Responder = suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData

/** A test world: GitHub fake (MockEngine), fakes for every seam, a temp download directory. */
@Suppress("LongParameterList") // Every seam of the service is configurable per test.
internal class UpdaterHarness(
    val key: TestKey = TestKey(),
    var manifestBytes: ByteArray = manifest().bytes(),
    var signatureBytes: ByteArray? = null,
    val installedApp: InstalledApp = FakeInstalledApp(),
    selector: ArtifactSelector = AndroidArtifactSelector,
    publicKeys: List<ByteArray>? = null,
    val settings: InMemorySettings = InMemorySettings(),
    var freeSpace: Long = Long.MAX_VALUE,
    val clock: FakeClock = FakeClock(Instant.fromEpochSeconds(1_800_000_000)),
    networkConfig: NetworkConfig = NetworkConfig(userAgent = "Telvy/test", maxRetries = 0),
    fileSystem: FileSystem = FileSystem.SYSTEM,
) {
    /** When set, the free-space provider throws it (like getFileStore's SecurityException on Android). */
    var freeSpaceFailure: Exception? = null

    /** When set, creating the download directory throws it. */
    var createDirFailure: Exception? = null

    val log = CallLog()
    val requests = mutableListOf<HttpRequestData>()
    val downloadDir: Path = Files.createTempDirectory("updater-test").toOkioPath()
    val inspector = FakeArchiveInspector(log)
    val osVerifier = FakeOsVerifier(log)
    val installer = FakeInstaller(log)
    val artifactBodies = mutableMapOf<String, ByteArray>()

    /** Overrides for specific URLs (redirects, streamed bodies). */
    val overrides = mutableMapOf<String, Responder>()

    init {
        manifest().artifacts.forEach { artifactBodies[it.url] = if (it.kind == "apk") ApkBody else DmgBody }
    }

    val engine = MockEngine { request ->
        requests += request
        val url = request.url.toString()
        overrides[url]?.let { return@MockEngine it(request) }
        when (url) {
            UpdateEndpoints.MANIFEST_URL -> {
                log.add("fetchManifest")
                respond(manifestBytes)
            }
            UpdateEndpoints.SIGNATURE_URL -> {
                log.add("fetchSignature")
                respond(signatureBytes ?: key.signatureFile(manifestBytes))
            }
            else -> {
                val body = artifactBodies[url] ?: return@MockEngine respond("", HttpStatusCode.NotFound)
                log.add("download")
                respond(ByteReadChannel(body), HttpStatusCode.OK)
            }
        }
    }

    val client: HttpClient = createHttpClient(engine, networkConfig)

    val service = DefaultUpdateService(
        httpClientProvider = lazyOf(client),
        settingsProvider = lazyOf(settings),
        installedApp = installedApp,
        archiveInspector = inspector,
        osSignatureVerifier = osVerifier,
        installer = installer,
        selector = RecordingSelector(log, selector),
        downloadDir = downloadDir,
        clock = clock,
        dispatchers = TestDispatchers,
        publicKeys = publicKeys ?: listOf(key.publicKey),
        location = ManifestLocation.Production,
        fileSystem = fileSystem,
        freeSpace = {
            freeSpaceFailure?.let { throw it }
            freeSpace
        },
        language = { "en" },
        createDownloadDir = {
            createDirFailure?.let { throw it }
            fileSystem.createDirectories(it)
        },
    )

    /** Records "verify" between the fetches and selection; the verifier itself is pure. */
    fun files(): List<Path> = FileSystem.SYSTEM.list(downloadDir)

    fun artifactRequests(): List<HttpRequestData> = requests.filter {
        it.url.toString() != UpdateEndpoints.MANIFEST_URL && it.url.toString() != UpdateEndpoints.SIGNATURE_URL
    }
}
