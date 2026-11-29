package tv.telvy.feature.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import tv.telvy.core.model.Account
import tv.telvy.data.auth.AuthError
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.auth.DeviceFlowState
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

public sealed interface SignInUiState {
    public data object Loading : SignInUiState

    public data class ShowCode(
        val userCode: String,
        val verificationUrl: String,
        val qr: QrMatrix,
        /** Updated every second from Clock, never negative. */
        val remaining: Duration,
    ) : SignInUiState {
        override fun toString(): String = "ShowCode(verificationUrl=$verificationUrl, remaining=$remaining)"
    }

    public data class Success(val account: Account) : SignInUiState

    public data class Error(val reason: SignInErrorReason) : SignInUiState
}

public enum class SignInErrorReason {
    StorageUnavailable,
    TooManyAccounts,
    Expired,
    Denied,
    ClientRejected,
    Network,
    Unknown,
}

public class SignInViewModel(
    private val repository: AuthRepository,
    private val clock: Clock,
    private val qrEncoder: QrEncoder = QrEncoder.Default,
) : ViewModel() {
    private val mutableState = MutableStateFlow<SignInUiState>(SignInUiState.Loading)
    private var job: Job? = null

    public val state: StateFlow<SignInUiState> = mutableState.asStateFlow()

    /** Idempotent while a flow is running. */
    public fun start() {
        if (job?.isActive == true) return
        mutableState.value = SignInUiState.Loading
        job = viewModelScope.launch { collect() }
    }

    /** New code (Expired / Denied / Network / Unknown). */
    public fun retry() {
        cancel()
        start()
    }

    /** Stops polling. */
    public fun cancel() {
        job?.cancel()
        job = null
    }

    private suspend fun collect() = coroutineScope {
        var countdown: Job? = null
        repository.signIn().collect { flowState ->
            countdown?.cancel()
            when (flowState) {
                DeviceFlowState.RequestingCode -> mutableState.value = SignInUiState.Loading
                is DeviceFlowState.AwaitingUser -> countdown = launch { showCode(flowState) }
                is DeviceFlowState.SignedIn -> mutableState.value = SignInUiState.Success(flowState.account)
                is DeviceFlowState.Failed -> mutableState.value = SignInUiState.Error(flowState.error.toReason())
            }
        }
    }

    private suspend fun showCode(awaiting: DeviceFlowState.AwaitingUser) {
        val qr = qrEncoder.encode(awaiting.qrContent)
        while (true) {
            val remaining = (awaiting.expiresAt - clock.now()).coerceAtLeast(Duration.ZERO)
            mutableState.value = SignInUiState.ShowCode(awaiting.userCode, awaiting.verificationUrl, qr, remaining)
            if (remaining == Duration.ZERO) break
            delay(TICK)
        }
    }

    private companion object {
        val TICK = 1.seconds
    }
}

internal fun AuthError.toReason(): SignInErrorReason = when (this) {
    AuthError.SecureStorageUnavailable -> SignInErrorReason.StorageUnavailable
    AuthError.TooManyAccounts -> SignInErrorReason.TooManyAccounts
    AuthError.CodeExpired -> SignInErrorReason.Expired
    AuthError.AccessDenied -> SignInErrorReason.Denied
    AuthError.ClientRejected -> SignInErrorReason.ClientRejected
    is AuthError.Network -> SignInErrorReason.Network
    is AuthError.Protocol -> SignInErrorReason.Unknown
}
