package tv.telvy.data.updater

import kotlinx.serialization.Serializable

/** Signed release manifest `telvy-update.json` (schema 1). Validated by [ManifestVerifier] after the signature. */
@Serializable
public data class UpdateManifest(
    /** Must be 1. */
    val schema: Int,
    /** [AppVersion] text. */
    val version: String,
    /** ISO-8601 UTC, informational. */
    val releasedAt: String,
    /** Plain text by language; "en" required. */
    val notes: Map<String, String>,
    val artifacts: List<Artifact>,
) {
    public enum class Platform { ANDROID, WINDOWS, MACOS, LINUX }

    @Serializable
    public data class Artifact(
        val platform: Platform,
        /** "apk", "msi", "dmg", "deb", "rpm". */
        val kind: String,
        /** "universal" (APK), "x64", "arm64". */
        val arch: String,
        val url: String,
        /** 1..MAX_ARTIFACT_BYTES. */
        val size: Long,
        /** 64 lowercase hex. */
        val sha256: String,
        /** APK only (required for kind == "apk", forbidden otherwise), e.g. "tv.telvy". */
        val packageName: String? = null,
        /** APK only, > 0. */
        val versionCode: Long? = null,
        /** APK only: non-empty set of 64-hex SHA-256 of the DER signing certificates. */
        val signingCertSha256: List<String>? = null,
    )
}
