package tv.telvy.tools.updatesigner

import kotlinx.serialization.json.Json
import tv.telvy.core.common.AppResult
import tv.telvy.core.security.Crypto
import tv.telvy.data.updater.AppVersion
import tv.telvy.data.updater.ManifestVerifier
import tv.telvy.data.updater.UpdateEndpoints
import tv.telvy.data.updater.UpdateManifest
import tv.telvy.data.updater.UpdateTrust
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import kotlin.io.encoding.Base64

/** One `--artifact <platform>:<kind>:<arch>:<path>` argument. */
internal data class ArtifactInput(
    val platform: UpdateManifest.Platform,
    val kind: String,
    val arch: String,
    val file: Path,
)

/** `--apk-*` values for the `android:apk:universal` artifact; the certificate hashes come from `apksigner`. */
internal data class ApkInput(val packageName: String, val versionCode: Long, val signingCertSha256: List<String>)

/** Deterministic `telvy-update.json` (AC-38): same inputs → same bytes. */
internal object ManifestBuilder {
    /** Fixed key order (declaration order, defaults encoded), null APK fields omitted, 4-space indent. */
    private val OutputJson = Json {
        prettyPrint = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val Sha256Hex = Regex("[0-9a-f]{64}")
    private const val ApkKind = "apk"
    private const val ArtifactArgParts = 4

    fun parseArtifact(text: String, workingDir: Path): ArtifactInput {
        val parts = text.split(':', limit = ArtifactArgParts)
        if (parts.size != ArtifactArgParts || parts.any { it.isEmpty() }) {
            usageError("--artifact must be <platform>:<kind>:<arch>:<path>")
        }
        val (platformName, kind, arch) = parts
        val platform = UpdateManifest.Platform.entries.firstOrNull { it.name.equals(platformName, ignoreCase = true) }
            ?: usageError("unknown platform '$platformName'")
        return ArtifactInput(platform, kind, arch, workingDir.resolve(parts.last()))
    }

    fun parseApk(packageName: String?, versionCode: String?, certs: List<String>): ApkInput? = when {
        packageName == null && versionCode == null && certs.isEmpty() -> null
        packageName == null || versionCode == null || certs.isEmpty() ->
            usageError("--apk-package, --apk-version-code and --apk-cert-sha256 must be given together")
        else -> apkInput(packageName, versionCode, certs)
    }

    private fun apkInput(packageName: String, versionCode: String, certs: List<String>): ApkInput {
        val code = versionCode.toLongOrNull() ?: 0
        if (code <= 0) usageError("--apk-version-code must be a positive integer")
        // `apksigner verify --print-certs` prints lowercase hex; colon-separated or uppercase forms are normalized.
        val normalized = certs.map { it.replace(":", "").lowercase() }.distinct().sorted()
        if (normalized.any { !Sha256Hex.matches(it) }) usageError("--apk-cert-sha256 must be 64 hex digits")
        return ApkInput(packageName, code, normalized)
    }

    fun parseReleasedAt(text: String?, now: Instant): String {
        val instant = if (text == null) {
            now
        } else {
            try {
                Instant.parse(text)
            } catch (e: DateTimeParseException) {
                usageError("--released-at must be an ISO-8601 UTC instant, e.g. 2026-01-31T12:00:00Z", e)
            }
        }
        return instant.truncatedTo(ChronoUnit.SECONDS).toString()
    }

    /** Hashes the files, builds and validates the manifest and returns its exact bytes (UTF-8, ending in `\n`). */
    fun build(
        version: String,
        releasedAt: String,
        notes: Map<String, String>,
        artifacts: List<ArtifactInput>,
        apk: ApkInput?,
    ): ByteArray {
        val appVersion = AppVersion.parse(version) ?: usageError("--version must be MAJOR.MINOR.PATCH")
        if (artifacts.isEmpty()) usageError("at least one --artifact is required")
        val apkArtifacts = artifacts.filter { it.isApk() }
        if (apk != null && apkArtifacts.isEmpty()) {
            usageError("--apk-* options need an android:apk:universal artifact")
        }
        if (apk == null && apkArtifacts.isNotEmpty()) usageError("the APK artifact needs the --apk-* options")
        val entries = artifacts.map { input ->
            val apkInput = apk?.takeIf { input.isApk() }
            UpdateManifest.Artifact(
                platform = input.platform,
                kind = input.kind,
                arch = input.arch,
                url = "${UpdateEndpoints.ARTIFACT_URL_PREFIX}v$appVersion/${input.file.fileName}",
                size = sizeOf(input.file),
                sha256 = sha256Hex(input.file),
                packageName = apkInput?.packageName,
                versionCode = apkInput?.versionCode,
                signingCertSha256 = apkInput?.signingCertSha256,
            )
        }.sortedWith(compareBy({ it.platform.ordinal }, { it.kind }, { it.arch }, { it.url }))
        if (entries.map { it.url }.toSet().size != entries.size) {
            usageError("artifact file names must be unique")
        }
        val manifest = UpdateManifest(
            schema = 1,
            version = appVersion.toString(),
            releasedAt = releasedAt,
            notes = notes.toSortedMap(),
            artifacts = entries,
        )
        val bytes = (OutputJson.encodeToString(UpdateManifest.serializer(), manifest) + "\n").encodeToByteArray()
        validate(bytes)
        return bytes
    }

    private fun ArtifactInput.isApk() =
        platform == UpdateManifest.Platform.ANDROID && kind == ApkKind && arch == "universal"

    private fun sizeOf(file: Path): Long {
        if (!Files.isRegularFile(file)) failure("artifact not found: $file")
        return Files.size(file)
    }

    /** Runs the app's own validation (V3) by signing with a throw-away key; the release key is not needed here. */
    private fun validate(bytes: ByteArray) {
        val seed = Crypto.randomBytes(KeyFile.SEED_BYTES)
        try {
            val publicKey = Ed25519Keys.publicKey(seed)
            val signature = Ed25519Keys.sign(seed, publicKey, UpdateTrust.DOMAIN.encodeToByteArray() + bytes)
            val result = ManifestVerifier.verify(bytes, signatureFileOf(signature), listOf(publicKey))
            if (result is AppResult.Failure) failure("manifest is not valid: ${result.error.message}")
        } finally {
            seed.fill(0)
        }
    }
}

/** Contents of a `.sig` file: Base64 of the 64-byte signature and a single `\n`. */
internal fun signatureFileOf(signature: ByteArray): ByteArray = (Base64.encode(signature) + "\n").encodeToByteArray()

/** Streaming SHA-256 (artifacts are up to 512 MiB), lowercase hex. */
internal fun sha256Hex(file: Path): String {
    val digest = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(file).use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().toHex()
}
