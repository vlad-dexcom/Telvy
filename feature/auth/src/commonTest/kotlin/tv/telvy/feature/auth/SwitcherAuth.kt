package tv.telvy.feature.auth

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.Account
import tv.telvy.core.model.Thumbnail
import tv.telvy.data.auth.AccountStatus
import tv.telvy.data.auth.AuthAccount
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.auth.DeviceFlowState

/**
 * A multi-account [AuthRepository] for the switcher tests: records every switch call, can suspend `switchTo` on
 * [gate], and fails `switchTo` while [fail] is set. Switching updates [activeAccount] like the real repository.
 */
class SwitcherAuth(
    accounts: List<AuthAccount> = emptyList(),
    active: Account? = null,
    load: AuthLoadState = AuthLoadState.Loaded,
) : AuthRepository {
    val calls = mutableListOf<String>()
    var gate: CompletableDeferred<Unit>? = null
    var fail = false
    var secureStorageAvailable = true

    override val accounts = MutableStateFlow(accounts)
    override val activeAccount = MutableStateFlow(active)
    override val loadState = MutableStateFlow(load)

    override suspend fun isSecureStorageAvailable(): Boolean = secureStorageAvailable

    override fun signIn(): Flow<DeviceFlowState> = emptyFlow()

    override suspend fun switchTo(accountId: String): AppResult<Unit> {
        calls += "switchTo:$accountId"
        gate?.await()
        if (fail) return AppResult.Failure(AppError.Storage("switch"))
        activeAccount.value = accounts.value.first { it.account.id == accountId }.account
        return AppResult.Success(Unit)
    }

    override suspend fun switchToGuest() {
        calls += "switchToGuest"
        activeAccount.value = null
    }

    override suspend fun signOut(accountId: String): AppResult<Unit> = AppResult.Success(Unit)
}

const val AvatarA = "https://yt3.ggpht.com/avatar-a=s88"
const val AvatarB = "https://lh3.googleusercontent.com/avatar-b=s88"

val accountA = Account("gaia-a-1111", "Anna Alpha", "anna@example.com", listOf(Thumbnail(AvatarA, 88, 88)))
val accountB = Account("gaia-b-2222", "Boris Beta", "boris@example.com", listOf(Thumbnail(AvatarB, 88, 88)))
val accountC = Account("gaia-c-3333", "Clara Gamma", "clara@example.com", emptyList())

fun signedIn(account: Account) = AuthAccount(account, AccountStatus.SignedIn)

fun reauth(account: Account) = AuthAccount(account, AccountStatus.ReauthRequired)
