package tv.telvy.feature.auth

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.Account
import tv.telvy.data.auth.AuthAccount
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.auth.DeviceFlowState

/** Each signIn() collection gets its own channel; tests push states into [sessions] and observe cancellation. */
class FakeAuthRepository : AuthRepository {
    val sessions = mutableListOf<Channel<DeviceFlowState>>()
    var cancelled = 0

    override val accounts: StateFlow<List<AuthAccount>> = MutableStateFlow(emptyList())
    override val activeAccount: StateFlow<Account?> = MutableStateFlow(null)
    override val loadState: StateFlow<AuthLoadState> = MutableStateFlow(AuthLoadState.Loaded)

    override suspend fun isSecureStorageAvailable(): Boolean = true

    override fun signIn(): Flow<DeviceFlowState> = flow {
        val channel = Channel<DeviceFlowState>(Channel.UNLIMITED)
        sessions += channel
        var completed = false
        try {
            for (state in channel) emit(state)
            completed = true
        } finally {
            if (!completed) cancelled++
        }
    }

    fun emit(state: DeviceFlowState) {
        sessions.last().trySend(state)
    }

    fun fail(error: Throwable) {
        sessions.last().close(error)
    }

    fun finish(state: DeviceFlowState) {
        emit(state)
        sessions.last().close()
    }

    override suspend fun switchTo(accountId: String): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun switchToGuest() = Unit

    override suspend fun signOut(accountId: String): AppResult<Unit> = AppResult.Success(Unit)
}

val sampleAccount = Account("0123456789abcdef0123456789abcdef", "Jane Doe", null, emptyList())

/** A deterministic encoder: an n×n checkerboard. */
val fakeQr = QrEncoder { QrMatrix(21, BooleanArray(21 * 21) { it % 2 == 0 }) }
