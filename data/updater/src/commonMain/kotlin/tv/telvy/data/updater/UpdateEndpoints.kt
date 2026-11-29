package tv.telvy.data.updater

/** Fixed GitHub Releases locations; the production service never takes URLs from anywhere else. */
public object UpdateEndpoints {
    public const val MANIFEST_URL: String =
        "https://github.com/vlad-dexcom/Telvy/releases/latest/download/telvy-update.json"
    public const val SIGNATURE_URL: String = "$MANIFEST_URL.sig"

    /** Every artifact URL must start with this + "v<version>/" followed by [A-Za-z0-9._-]{1,128}. */
    public const val ARTIFACT_URL_PREFIX: String = "https://github.com/vlad-dexcom/Telvy/releases/download/"

    /** Hosts a response may come from after redirects (GitHub asset CDN). Anything else → UntrustedHost. */
    public val ALLOWED_HOSTS: Set<String> = setOf(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )
}

/** Manifest/signature URLs used by a service instance; tests and AC-23 use a local test manifest. */
internal data class ManifestLocation(val manifestUrl: String, val signatureUrl: String) {
    internal companion object {
        val Production = ManifestLocation(UpdateEndpoints.MANIFEST_URL, UpdateEndpoints.SIGNATURE_URL)
    }
}
