package tv.telvy.data.auth

import tv.telvy.core.common.AppError
import tv.telvy.core.security.Secret
import kotlin.time.Instant

public sealed interface TokenResult {
    /** [accessToken] is a [Secret]: `toString()` never shows the value. */
    public data class Token(val accessToken: Secret, val expiresAt: Instant) : TokenResult

    public data object NotSignedIn : TokenResult

    public data object ReauthRequired : TokenResult

    public data object SecureStorageUnavailable : TokenResult

    /** Transient (network/5xx); stored credentials are kept. */
    public data class Failure(val error: AppError) : TokenResult
}

public interface AccessTokenProvider {
    /** Cached token if it is valid for > 60 s, else refreshes. Single-flight per account. */
    public suspend fun accessToken(accountId: String): TokenResult

    /**
     * Called after a 401 with [rejected]. If a different (newer) token is already cached it is returned without
     * a request; otherwise one forced refresh is performed (single-flight shared with [accessToken]).
     */
    public suspend fun refreshAfterRejection(accountId: String, rejected: Secret): TokenResult
}
