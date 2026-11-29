package tv.telvy.data.auth

import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.model.Account
import tv.telvy.core.security.Secret
import tv.telvy.core.security.SecureStorage
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock

/** Entry point for DI (app-shells). One instance per process; it is both repository and token provider. */
public class DefaultAuthRepository(
    storage: SecureStorage,
    oauthHttpClient: HttpClient,
    profileSource: AccountProfileSource,
    clock: Clock,
    dispatchers: DispatcherProvider,
    scope: CoroutineScope,
) : AuthRepository, AccessTokenProvider {
    private val api = OAuthApi(oauthHttpClient)
    private val session = AuthSession(AuthStore(storage), api, dispatchers, scope)
    private val tokens = TokenRefresher(session, api, clock)
    private val signIn = SignInCoordinator(session, DeviceAuthorization(api, clock), profileSource, clock)

    override val accounts: StateFlow<List<AuthAccount>> get() = session.accounts

    override val activeAccount: StateFlow<Account?> get() = session.activeAccount

    override val loadState: StateFlow<AuthLoadState> get() = session.loadState

    @Suppress("TooGenericExceptionCaught")
    override suspend fun isSecureStorageAvailable(): Boolean = try {
        !session.state().unavailable && session.store.isAvailable()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    override fun signIn(): Flow<DeviceFlowState> = signIn.signIn()

    @Suppress("TooGenericExceptionCaught")
    override suspend fun switchTo(accountId: String): AppResult<Unit> = session.mutate { state ->
        if (state.entry(accountId)?.credential == null) {
            return@mutate state to AppResult.Failure(AppError.Storage("Unknown or re-auth-required account"))
        }
        val next = state.copy(activeId = accountId)
        try {
            session.store.writeIndex(next.index)
            next to AppResult.Success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state to AppResult.Failure(AppError.Storage("Could not save the active account", e))
        }
    }

    @Suppress("TooGenericExceptionCaught")
    override suspend fun switchToGuest() {
        session.mutate { state ->
            val next = state.copy(activeId = null)
            if (!state.unavailable && state.activeId != null) {
                try {
                    session.store.writeIndex(next.index)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(AuthSession.TAG, e) { "Could not save guest mode" }
                }
            }
            next to Unit
        }
    }

    /**
     * Local data is deleted first (index → credential → profile), then the refresh token is revoked. Both survive
     * cancellation of the caller: the deletion runs non-cancellably and the revoke is launched in the session scope
     * from inside it.
     */
    override suspend fun signOut(accountId: String): AppResult<Unit> {
        val (revoke, result) = session.mutate { state ->
            val entry = state.entry(accountId)
                ?: return@mutate state to (null to AppResult.Failure(AppError.Storage("Unknown account")))
            val next = state.copy(
                entries = state.entries - entry,
                activeId = state.activeId.takeIf { it != accountId },
            )
            // Each step is attempted even if an earlier one fails, so as much as possible is deleted.
            val failure = listOfNotNull(
                attempt { session.store.writeIndex(next.index) },
                attempt { session.store.removeCredential(accountId) },
                attempt { session.store.removeProfile(accountId) },
            ).firstOrNull()
            val result: AppResult<Unit> = failure
                ?.let { AppResult.Failure(AppError.Storage("Could not delete the account", it)) }
                ?: AppResult.Success(Unit)
            val revoke = entry.credential?.let { session.scope.launch { session.revokeQuietly(it.refreshToken) } }
            next to (revoke to result)
        }
        revoke?.join()
        return result
    }

    override suspend fun accessToken(accountId: String): TokenResult = tokens.accessToken(accountId)

    override suspend fun refreshAfterRejection(accountId: String, rejected: Secret): TokenResult =
        tokens.refreshAfterRejection(accountId, rejected)

    override fun toString(): String = "DefaultAuthRepository"

    @Suppress("TooGenericExceptionCaught")
    private suspend fun attempt(block: suspend () -> Unit): Exception? = try {
        block()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e
    }
}
