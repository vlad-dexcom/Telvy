package tv.telvy.app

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

/** An already loaded AuthRepository with [account] active (null = guest); sign-in and account actions do nothing. */
internal class LoadedAuth(account: Account?) : AuthRepository {
    override val accounts = MutableStateFlow(listOfNotNull(account).map { AuthAccount(it, AccountStatus.SignedIn) })
    override val activeAccount = MutableStateFlow(account)
    override val loadState = MutableStateFlow(AuthLoadState.Loaded)

    override suspend fun isSecureStorageAvailable(): Boolean = true

    override fun signIn(): Flow<DeviceFlowState> = emptyFlow()

    override suspend fun switchTo(accountId: String): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun switchToGuest() = Unit

    override suspend fun signOut(accountId: String): AppResult<Unit> = AppResult.Success(Unit)
}
