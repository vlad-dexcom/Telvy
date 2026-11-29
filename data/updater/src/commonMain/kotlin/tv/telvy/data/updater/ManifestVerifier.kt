package tv.telvy.data.updater

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.security.Crypto
import kotlin.io.encoding.Base64

/** Pure, platform-independent part of V2–V4; used by the app and by :tools:update-signer. */
public object ManifestVerifier {
    public const val MAX_MANIFEST_BYTES: Int = 64 * 1024
    public const val MAX_ARTIFACT_BYTES: Long = 512L * 1024 * 1024

    /** Upper bound of a signature file (Base64 of 64 bytes is 88 chars + optional '\n'). */
    public const val MAX_SIGNATURE_BYTES: Int = 256

    /**
     * V2 then V3 parsing/validation. Signature file = Base64 of 64 bytes, optional single trailing '\n'. Failures are
     * [AppError.Security] (`ManifestTooLarge`, `SignatureInvalid`) or [AppError.Parsing] (`ManifestMalformed`,
     * `UnsupportedSchema`) whose message starts with the [UpdateError] name.
     */
    public fun verify(
        manifest: ByteArray,
        signatureFile: ByteArray,
        publicKeys: List<ByteArray>,
    ): AppResult<UpdateManifest> = when (val result = verifyManifest(manifest, signatureFile, publicKeys)) {
        is VerifyResult.Valid -> AppResult.Success(result.manifest)
        is VerifyResult.Invalid -> AppResult.Failure(
            when (result.error) {
                UpdateError.ManifestTooLarge, UpdateError.SignatureInvalid -> AppError.Security(result.describe())
                else -> AppError.Parsing(result.describe())
            },
        )
    }
}

internal sealed interface VerifyResult {
    data class Valid(val manifest: UpdateManifest) : VerifyResult

    /** [detail] never contains manifest contents (AC-36). */
    data class Invalid(val error: UpdateError, val detail: String = "") : VerifyResult {
        fun describe(): String = if (detail.isEmpty()) error.name else "${error.name}: $detail"
    }
}

private const val SignatureBytes = 64
private const val MaxNotesChars = 4000
private const val MaxFileNameChars = 128

internal val ManifestJson: Json = Json {
    ignoreUnknownKeys = false
    isLenient = false
    allowSpecialFloatingPointValues = false
    explicitNulls = false
}

@Suppress("ReturnCount") // One early return per verification step; parsing only after the signature.
internal fun verifyManifest(manifest: ByteArray, signatureFile: ByteArray, publicKeys: List<ByteArray>): VerifyResult {
    val tooLarge = manifest.size > ManifestVerifier.MAX_MANIFEST_BYTES ||
        signatureFile.size > ManifestVerifier.MAX_SIGNATURE_BYTES
    if (tooLarge) {
        return VerifyResult.Invalid(UpdateError.ManifestTooLarge)
    }
    val signature = decodeSignature(signatureFile) ?: return VerifyResult.Invalid(UpdateError.SignatureInvalid)
    val message = UpdateTrust.DOMAIN.encodeToByteArray() + manifest
    if (publicKeys.none { Crypto.ed25519Verify(it, message, signature) }) {
        return VerifyResult.Invalid(UpdateError.SignatureInvalid)
    }
    // Only signed bytes reach the parser (§7 decision 2).
    return parseManifest(manifest)
}

@Suppress("ReturnCount") // Guard clauses over untrusted input.
private fun decodeSignature(file: ByteArray): ByteArray? {
    val text = runCatching { file.decodeToString(throwOnInvalidSequence = true) }.getOrNull() ?: return null
    val base64 = if (text.endsWith('\n')) text.dropLast(1) else text
    val bytes = runCatching { Base64.Default.decode(base64) }.getOrNull() ?: return null
    // Canonical encoding only (no ignored trailing bits).
    return bytes.takeIf { it.size == SignatureBytes && Base64.Default.encode(it) == base64 }
}

@Suppress("ReturnCount", "SwallowedException") // Guard clauses; parser details never reach logs (AC-36).
private fun parseManifest(bytes: ByteArray): VerifyResult {
    val text = runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
        ?: return VerifyResult.Invalid(UpdateError.ManifestMalformed, "not UTF-8")
    val element = try {
        ManifestJson.parseToJsonElement(text)
    } catch (e: SerializationException) {
        return VerifyResult.Invalid(UpdateError.ManifestMalformed, "not JSON")
    }
    val schema = ((element as? JsonObject)?.get("schema") as? JsonPrimitive)
        ?.takeIf { !it.isString }?.intOrNull
        ?: return VerifyResult.Invalid(UpdateError.ManifestMalformed, "schema")
    if (schema != 1) return VerifyResult.Invalid(UpdateError.UnsupportedSchema)
    val manifest = try {
        ManifestJson.decodeFromJsonElement(UpdateManifest.serializer(), element)
    } catch (e: SerializationException) {
        return VerifyResult.Invalid(UpdateError.ManifestMalformed, "structure")
    } catch (e: IllegalArgumentException) {
        return VerifyResult.Invalid(UpdateError.ManifestMalformed, "structure")
    }
    val problem = validate(manifest) ?: return VerifyResult.Valid(manifest)
    return VerifyResult.Invalid(UpdateError.ManifestMalformed, problem)
}

private val Sha256Hex = Regex("[0-9a-f]{64}")
private val FileName = Regex("[A-Za-z0-9._-]{1,$MaxFileNameChars}")
private val NotesLanguage = Regex("[a-z]{2,3}(-[A-Za-z0-9]{2,8})?")
private val PackageNamePattern = Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")
private val KindsByPlatform = mapOf(
    UpdateManifest.Platform.ANDROID to setOf("apk"),
    UpdateManifest.Platform.WINDOWS to setOf("msi"),
    UpdateManifest.Platform.MACOS to setOf("dmg"),
    UpdateManifest.Platform.LINUX to setOf("deb", "rpm"),
)
private val Arches = setOf("universal", "x64", "arm64")

/** Returns a short reason (never manifest contents), or null when valid. */
@Suppress("ReturnCount") // One early return per rule.
private fun validate(manifest: UpdateManifest): String? {
    val version = AppVersion.parse(manifest.version) ?: return "version"
    if (manifest.notes["en"] == null) return "notes.en missing"
    if (manifest.notes.any { (language, text) -> !NotesLanguage.matches(language) || text.length > MaxNotesChars }) {
        return "notes"
    }
    if (manifest.artifacts.isEmpty()) return "artifacts empty"
    manifest.artifacts.forEachIndexed { index, artifact ->
        validateArtifact(artifact, version)?.let { return "artifacts[$index].$it" }
    }
    return null
}

@Suppress("ReturnCount", "CyclomaticComplexMethod")
private fun validateArtifact(artifact: UpdateManifest.Artifact, version: AppVersion): String? {
    if (artifact.kind !in KindsByPlatform.getValue(artifact.platform)) return "kind"
    if (artifact.arch !in Arches || (artifact.kind == "apk") != (artifact.arch == "universal")) return "arch"
    if (artifact.size !in 1..ManifestVerifier.MAX_ARTIFACT_BYTES) return "size"
    if (!Sha256Hex.matches(artifact.sha256)) return "sha256"
    if (!isValidArtifactUrl(artifact.url, version)) return "url"
    val apkFields = listOf(artifact.packageName, artifact.versionCode, artifact.signingCertSha256)
    if (artifact.kind != "apk") return if (apkFields.any { it != null }) "apk fields on non-apk" else null
    val certs = artifact.signingCertSha256
    return when {
        artifact.packageName == null || !PackageNamePattern.matches(artifact.packageName) -> "packageName"
        artifact.versionCode == null || artifact.versionCode <= 0 -> "versionCode"
        certs.isNullOrEmpty() || certs.any { !Sha256Hex.matches(it) } || certs.toSet().size != certs.size ->
            "signingCertSha256"
        else -> null
    }
}

internal fun isValidArtifactUrl(url: String, version: AppVersion): Boolean {
    val prefix = "${UpdateEndpoints.ARTIFACT_URL_PREFIX}v$version/"
    if (!url.startsWith(prefix)) return false
    val name = url.substring(prefix.length)
    return FileName.matches(name) && ".." !in name && name != "."
}
