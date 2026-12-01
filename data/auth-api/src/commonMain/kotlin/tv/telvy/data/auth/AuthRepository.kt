package tv.telvy.data.auth

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.Account

public interface AuthRepository {
    /** Accounts in sign-in order; empty when signed out or SecureStorage is unavailable. */
    public val accounts: StateFlow<List<AuthAccount>>

    /** null = guest. Only a SignedIn account can be active. */
    public val activeAccount: StateFlow<Account?>

    public suspend fun isSecureStorageAvailable(): Boolean

    /**
     * Starts at Loading; moves once to Loaded or StorageUnavailable, published together with [accounts] and
     * [activeAccount]. While Loading, an empty [accounts] and a null [activeAccount] mean "unknown", not "signed out":
     * consumers must not act on them (e.g. delete per-account data). Read `loadState.value` before `accounts.value`:
     * the accounts are published first, so a consumer that sees Loaded also sees the loaded accounts. Do not rely on
     * `combine(loadState, accounts)` values for that: it may pair Loaded with a stale account list.
     */
    public val loadState: StateFlow<AuthLoadState>

    /**
     * Cold flow. Each collection starts a new device authorization and cancels any other running one.
     * Terminal states: SignedIn, Failed. Cancelling the collector stops polling immediately.
     * On success the account is persisted and becomes active; signing in an account that already exists
     * replaces its credentials (old refresh token revoked) and keeps its position.
     */
    public fun signIn(): Flow<DeviceFlowState>

    /** Fails with AppError.Storage for an unknown or ReauthRequired account. */
    public suspend fun switchTo(accountId: String): AppResult<Unit>

    /** Cannot fail: the guest identity is always available. */
    public suspend fun switchToGuest()

    /**
     * Revokes the refresh token (best effort, ≤ 10 s) and always deletes local credentials and profile.
     * If it was the active account, the app becomes guest (no automatic switch to another identity).
     */
    public suspend fun signOut(accountId: String): AppResult<Unit>

    public companion object {
        /** The most accounts kept at once; signing in another one fails with [AuthError.TooManyAccounts]. */
        public const val MAX_ACCOUNTS: Int = 10
    }
}
