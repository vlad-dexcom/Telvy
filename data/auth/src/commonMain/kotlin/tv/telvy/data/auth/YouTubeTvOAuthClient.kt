package tv.telvy.data.auth

/** Embedded YouTube TV OAuth client. Values are source constants; nothing reads them from network or settings. */
internal object YouTubeTvOAuthClient {
    // Public "installed app" client of the YouTube TV application (plan §6: rotation only via an app release).
    const val CLIENT_ID: String = "861556708454-d6dlm3lh05idd8npek18k6be8ba3oc68.apps.googleusercontent.com"
    const val CLIENT_SECRET: String = "SboVhoG9s0rNafixCSGGKXAT"

    // An OAuth scope identifier, not a URL that is ever requested (§3.1 is unaffected).
    const val SCOPE: String = "http://gdata.youtube.com https://www.googleapis.com/auth/youtube-paid-content"
    const val DEVICE_CODE_URL: String = "https://oauth2.googleapis.com/device/code"
    const val TOKEN_URL: String = "https://oauth2.googleapis.com/token"
    const val REVOKE_URL: String = "https://oauth2.googleapis.com/revoke"
    const val DEVICE_GRANT_TYPE: String = "urn:ietf:params:oauth:grant-type:device_code"
}
