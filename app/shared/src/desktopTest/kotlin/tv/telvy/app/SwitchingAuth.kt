package tv.telvy.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.Account
import tv.telvy.data.auth.AccountStatus
import tv.telvy.data.auth.AuthAccount
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.auth.DeviceFlowState

/**
 * account-switcher test double: a loaded multi-account [AuthRepository] that records switch calls (thread-safe:
 * the switcher calls it from its own coroutines) and switches like the real one.
 */
internal class SwitchingAuth(
    accounts: List<AuthAccount> = listOf(SignedInA, SignedInB),
    active: Account? = AnnaAccount,
    load: AuthLoadState = AuthLoadState.Loaded,
) : AuthRepository {
    private val recorded = java.util.concurrent.CopyOnWriteArrayList<String>()
    val calls: List<String> get() = recorded.toList()
    var gate: CompletableDeferred<Unit>? = null

    override val accounts = MutableStateFlow(accounts)
    override val activeAccount = MutableStateFlow(active)
    override val loadState = MutableStateFlow(load)

    override suspend fun isSecureStorageAvailable(): Boolean = true

    override fun signIn(): Flow<DeviceFlowState> = emptyFlow()

    override suspend fun switchTo(accountId: String): AppResult<Unit> {
        recorded += "switchTo:$accountId"
        gate?.await()
        activeAccount.value = accounts.value.first { it.account.id == accountId }.account
        return AppResult.Success(Unit)
    }

    override suspend fun switchToGuest() {
        recorded += "switchToGuest"
        activeAccount.value = null
    }

    override suspend fun signOut(accountId: String): AppResult<Unit> = AppResult.Success(Unit)
}

// No avatars: UI tests make no image requests (the URL filter is covered by :feature:auth AC-15).
internal val AnnaAccount = Account("gaia-anna-0001", "Anna Alpha", "anna@example.com", emptyList())
internal val BorisAccount = Account("gaia-boris-0002", "Boris Beta", "boris@example.com", emptyList())
internal val SignedInA = AuthAccount(AnnaAccount, AccountStatus.SignedIn)
internal val SignedInB = AuthAccount(BorisAccount, AccountStatus.SignedIn)
