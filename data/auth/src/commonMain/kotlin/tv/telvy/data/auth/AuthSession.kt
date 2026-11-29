package tv.telvy.data.auth

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.model.Account
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.security.Secret
import tv.telvy.core.security.SecureStorageUnavailableException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds

/** An indexed account; [credential] is null when the account is ReauthRequired. */
internal class AccountEntry(val id: String, val profile: StoredProfile, val credential: StoredCredential?) {
    val status: AccountStatus get() = if (credential == null) AccountStatus.ReauthRequired else AccountStatus.SignedIn

    fun toAccount(): Account = Account(
        id = id,
        displayName = profile.displayName,
        email = profile.email,
        avatar = profile.avatarUrl?.let { listOf(Thumbnail(it, 0, 0)) }.orEmpty(),
    )

    override fun toString(): String = "AccountEntry(id=$id, status=$status)"
}

internal data class AuthState(val unavailable: Boolean, val entries: List<AccountEntry>, val activeId: String?) {
    fun entry(id: String): AccountEntry? = entries.firstOrNull { it.id == id }

    val index: StoredIndex get() = StoredIndex(entries.map { it.id }, activeId)

    companion object {
        val Unavailable = AuthState(unavailable = true, entries = emptyList(), activeId = null)
        val Empty = AuthState(unavailable = false, entries = emptyList(), activeId = null)
    }
}

/**
 * In-memory mirror of the secure storage plus the lock that serializes every state change and storage write.
 * Loading happens once, in the background; every operation awaits it.
 */
internal class AuthSession(
    val store: AuthStore,
    private val api: OAuthApi,
    val dispatchers: DispatcherProvider,
    val scope: CoroutineScope,
) {
    private val mutex = Mutex()
    private var current = AuthState.Empty
    private val accountsFlow = MutableStateFlow<List<AuthAccount>>(emptyList())
    private val activeFlow = MutableStateFlow<Account?>(null)
    private val loadStateFlow = MutableStateFlow(AuthLoadState.Loading)
    private val loading: Deferred<Unit> = scope.async(dispatchers.io) { mutex.withLock { publish(load()) } }

    val accounts: StateFlow<List<AuthAccount>> = accountsFlow.asStateFlow()
    val activeAccount: StateFlow<Account?> = activeFlow.asStateFlow()

    /** Published after accounts/activeAccount, so a collector that sees Loaded also sees the loaded accounts. */
    val loadState: StateFlow<AuthLoadState> = loadStateFlow.asStateFlow()

    /** Snapshot after loading. */
    suspend fun state(): AuthState {
        loading.await()
        return mutex.withLock { current }
    }

    /**
     * Runs [block] under the state lock (after loading); a returned state replaces the current one.
     * Non-cancellable: once started, a mutation's storage writes and the in-memory state always complete together,
     * even if the caller is cancelled midway (no orphaned credential, no stale active account).
     */
    suspend fun <T> mutate(block: suspend (AuthState) -> Pair<AuthState, T>): T = withContext(NonCancellable) {
        loading.await()
        mutex.withLock {
            val (next, result) = block(current)
            publish(next)
            result
        }
    }

    /** Best effort, ≤ 10 s; failures are logged without the token and never thrown. */
    suspend fun revokeQuietly(token: Secret) {
        val result = withTimeoutOrNull(REVOKE_TIMEOUT) { api.revoke(token) }
        when (result) {
            null -> Log.w(TAG) { "Token revocation timed out" }
            is OAuthResult.Ok -> Unit
            is OAuthResult.Error -> Log.w(TAG) { "Token revocation rejected: ${result.code}" }
            is OAuthResult.Transient -> Log.w(TAG) { "Token revocation failed: ${result.error.message}" }
            is OAuthResult.Malformed -> Log.w(TAG) { "Token revocation failed: ${result.message}" }
        }
    }

    private fun publish(state: AuthState) {
        current = state
        accountsFlow.value = state.entries.map { AuthAccount(it.toAccount(), it.status) }
        activeFlow.value = state.activeId?.let { id -> state.entry(id)?.takeIf { it.credential != null } }?.toAccount()
        loadStateFlow.value = if (state.unavailable) AuthLoadState.StorageUnavailable else AuthLoadState.Loaded
    }

    @Suppress("TooGenericExceptionCaught") // AC-15: no exception escapes loading.
    private suspend fun load(): AuthState = try {
        if (store.isAvailable()) loadIndexed() else AuthState.Unavailable
    } catch (e: CancellationException) {
        throw e
    } catch (e: SecureStorageUnavailableException) {
        Log.w(TAG, e) { "Secure storage unavailable" }
        AuthState.Unavailable
    } catch (e: Exception) {
        Log.w(TAG, e) { "Failed to load accounts" }
        AuthState.Unavailable
    }

    @Suppress("ReturnCount")
    private suspend fun loadIndexed(): AuthState {
        val index = when (val read = store.readIndex()) {
            IndexRead.Missing -> return AuthState.Empty
            is IndexRead.Corrupted -> {
                Log.w(TAG) { "Corrupted account index; resetting" }
                store.removeIndex()
                read.recoveredIds.forEach { store.removeAccountKeys(it) }
                return AuthState.Empty
            }
            is IndexRead.Present -> read.index
        }
        val entries = index.accounts.map { id ->
            val credential = store.readCredential(id)
            // A corrupted credential is useless: delete it, the account needs a new sign-in.
            if (credential == null) store.removeCredential(id)
            AccountEntry(id, store.readProfile(id) ?: StoredProfile("", "", null, null), credential)
        }
        val active = index.active?.takeIf { id -> entries.any { it.id == id && it.credential != null } }
        val state = AuthState(unavailable = false, entries = entries, activeId = active)
        if (active != index.active) store.writeIndex(state.index)
        return state
    }

    companion object {
        const val TAG = "Auth"
        const val MAX_ACCOUNTS = 10
        private val REVOKE_TIMEOUT = 10.seconds
    }
}
