package tv.telvy.data.updater

/** Desktop code-signing identities, set by `packaging` (null = not available for this build, §7 decision 8). */
public object DesktopSigningIdentity {
    /** Apple Developer Team ID of the DMG signature, e.g. "ABCDE12345". */
    public val MACOS_TEAM_ID: String? = null

    /** SHA-256 (hex) of the Authenticode leaf certificate (DER) of the MSI. */
    public val WINDOWS_SIGNER_CERT_SHA256: String? = null
}
