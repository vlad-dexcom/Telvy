package tv.telvy.data.youtube.innertube

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.Account
import tv.telvy.core.security.Secret
import tv.telvy.data.auth.AccessTokenProvider
import tv.telvy.data.auth.AccountStatus
import tv.telvy.data.auth.AuthAccount
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.auth.DeviceFlowState
import tv.telvy.data.auth.TokenResult
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class AccountCallsTest {
    private val account = Account("acct", "Test", null, emptyList())

    private val auth = object : AuthRepository {
        override val accounts = MutableStateFlow<List<AuthAccount>>(emptyList())
        override val activeAccount = MutableStateFlow<Account?>(null)
        override val loadState = MutableStateFlow(AuthLoadState.Loading)
        override suspend fun isSecureStorageAvailable() = true
        override fun signIn(): Flow<DeviceFlowState> = emptyFlow()
        override suspend fun switchTo(accountId: String): AppResult<Unit> = AppResult.Success(Unit)
        override suspend fun switchToGuest() = Unit
        override suspend fun signOut(accountId: String): AppResult<Unit> = AppResult.Success(Unit)
    }

    private val tokens = object : AccessTokenProvider {
        override suspend fun accessToken(accountId: String) = TokenResult.NotSignedIn
        override suspend fun refreshAfterRejection(accountId: String, rejected: Secret) = TokenResult.NotSignedIn
    }

    /** #74: while accounts are loading, an empty or partial list is "unknown" and never reaches the purge. */
    @Test
    fun listedAccountIdsEmitsNothingWhileLoading() = runTest {
        val emitted = mutableListOf<Set<String>>()
        backgroundScope.launch { AccountCalls(auth, tokens).listedAccountIds().collect { emitted += it } }
        runCurrent()
        auth.accounts.value = listOf(AuthAccount(account, AccountStatus.SignedIn))
        runCurrent()
        assertEquals(emptyList(), emitted)

        auth.loadState.value = AuthLoadState.Loaded
        runCurrent()
        assertEquals(listOf(setOf("acct")), emitted)
    }
}
