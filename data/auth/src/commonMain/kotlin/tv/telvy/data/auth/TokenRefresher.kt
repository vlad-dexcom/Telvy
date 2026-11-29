package tv.telvy.data.auth

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tv.telvy.core.common.AppError
import tv.telvy.core.common.Log
import tv.telvy.core.security.Secret
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Access tokens with a single in-flight refresh per account (AC-19…22). */
internal class TokenRefresher(
    private val session: AuthSession,
    private val api: OAuthApi,
    private val clock: Clock,
) {
    private val inFlightLock = Mutex()
    private val inFlight = mutableMapOf<String, Deferred<TokenResult>>()

    suspend fun accessToken(accountId: String): TokenResult = tokenOr(accountId) { credential ->
        credential.validToken(MIN_VALIDITY)
    }

    suspend fun refreshAfterRejection(accountId: String, rejected: Secret): TokenResult = tokenOr(accountId) {
        it.validToken(Duration.ZERO)?.takeIf { token -> token.accessToken != rejected }
    }

    /** Returns [reusable] of the current credential if non-null, else joins or starts the account's refresh. */
    @Suppress("ReturnCount")
    private suspend fun tokenOr(accountId: String, reusable: (StoredCredential) -> TokenResult.Token?): TokenResult {
        val state = session.state()
        val entry = state.entry(accountId)
        val credential = entry?.credential
        val blocked = when {
            state.unavailable -> TokenResult.SecureStorageUnavailable
            entry == null -> TokenResult.NotSignedIn
            credential == null -> TokenResult.ReauthRequired
            else -> reusable(credential)
        }
        if (blocked != null) return blocked
        val refresh = inFlightLock.withLock {
            inFlight[accountId] ?: run {
                // Another caller may have refreshed between the check above and taking the lock.
                session.state().entry(accountId)?.credential?.let(reusable)?.let { return it }
                session.scope.async(session.dispatchers.io) {
                    try {
                        refresh(accountId)
                    } finally {
                        withContext(NonCancellable) { inFlightLock.withLock { inFlight.remove(accountId) } }
                    }
                }.also { inFlight[accountId] = it }
            }
        }
        return refresh.await()
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun refresh(accountId: String): TokenResult {
        val used = session.state().entry(accountId)?.credential ?: return TokenResult.ReauthRequired
        return when (val result = api.refresh(used.refreshToken)) {
            is OAuthResult.Ok -> store(accountId, used, result.value)
            is OAuthResult.Error -> if (result.code == INVALID_GRANT) {
                markReauthRequired(accountId, used)
                TokenResult.ReauthRequired
            } else {
                TokenResult.Failure(AppError.Security("Token refresh rejected: ${result.code.take(MAX_CODE)}"))
            }
            is OAuthResult.Transient -> TokenResult.Failure(result.error)
            is OAuthResult.Malformed -> TokenResult.Failure(AppError.Unknown(result.message))
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun store(accountId: String, used: StoredCredential, tokens: OAuthTokens): TokenResult {
        val expiresAt = clock.now() + tokens.expiresIn
        val updated = StoredCredential(
            refreshToken = tokens.refreshToken ?: used.refreshToken,
            accessToken = tokens.accessToken,
            accessExpiresAtMs = expiresAt.toEpochMilliseconds(),
            scope = tokens.scope ?: used.scope,
        )
        session.mutate { state ->
            val entry = state.entry(accountId)
            // Signed out or re-signed in meanwhile: the new tokens must not resurrect the old credential.
            if (entry?.credential?.refreshToken != used.refreshToken) return@mutate state to Unit
            try {
                session.store.writeCredential(accountId, updated)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(AuthSession.TAG, e) { "Could not persist refreshed credential" }
            }
            state.replace(AccountEntry(accountId, entry.profile, updated)) to Unit
        }
        return TokenResult.Token(tokens.accessToken, Instant.fromEpochMilliseconds(updated.accessExpiresAtMs))
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun markReauthRequired(accountId: String, used: StoredCredential) {
        session.mutate { state ->
            val entry = state.entry(accountId)
            if (entry?.credential?.refreshToken != used.refreshToken) return@mutate state to Unit
            val next = state.replace(AccountEntry(accountId, entry.profile, credential = null)).let {
                if (it.activeId == accountId) it.copy(activeId = null) else it
            }
            try {
                session.store.removeCredential(accountId)
                if (next.activeId != state.activeId) session.store.writeIndex(next.index)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(AuthSession.TAG, e) { "Could not delete rejected credential" }
            }
            next to Unit
        }
    }

    private fun StoredCredential.validToken(minValidity: Duration): TokenResult.Token? {
        val token = accessToken ?: return null
        val expiresAt = Instant.fromEpochMilliseconds(accessExpiresAtMs)
        return if (expiresAt - clock.now() > minValidity) TokenResult.Token(token, expiresAt) else null
    }

    private companion object {
        const val INVALID_GRANT = "invalid_grant"
        const val MAX_CODE = 64
        val MIN_VALIDITY = 60.seconds
    }
}

internal fun AuthState.replace(entry: AccountEntry): AuthState =
    copy(entries = entries.map { if (it.id == entry.id) entry else it })
