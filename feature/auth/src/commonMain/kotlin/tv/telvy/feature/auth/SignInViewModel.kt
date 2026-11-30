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
import kotlin.coroutines.cancellation.CancellationException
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
        /** Polling keeps failing with network errors; it continues until the code expires. */
        val connectionProblem: Boolean = false,
    ) : SignInUiState {
        override fun toString(): String =
            "ShowCode(verificationUrl=$verificationUrl, remaining=$remaining, connectionProblem=$connectionProblem)"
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

    // A finished flow (Success/Error) is only restarted by retry(), not by start() on screen re-entry.
    private var finished = false
    private var successReported = false

    public val state: StateFlow<SignInUiState> = mutableState.asStateFlow()

    /** Idempotent while a flow is running; after a terminal state only [retry] starts a new one. */
    public fun start() {
        if (job?.isActive == true || finished) return
        mutableState.value = SignInUiState.Loading
        job = viewModelScope.launch { collect() }
    }

    /** New code (Expired / Denied / Network / Unknown). */
    public fun retry() {
        cancel()
        finished = false
        start()
    }

    /** Stops polling. */
    public fun cancel() {
        job?.cancel()
        job = null
    }

    /** Unexpected failures end as Error(Unknown); their messages may echo server data and are never logged. */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun collect() {
        try {
            collectStates()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            finish(SignInUiState.Error(SignInErrorReason.Unknown))
        }
    }

    private suspend fun collectStates() = coroutineScope {
        var countdown: Job? = null
        repository.signIn().collect { flowState ->
            countdown?.cancel()
            when (flowState) {
                DeviceFlowState.RequestingCode -> mutableState.value = SignInUiState.Loading
                is DeviceFlowState.AwaitingUser -> countdown = launch { showCode(flowState) }
                is DeviceFlowState.SignedIn -> finish(SignInUiState.Success(flowState.account))
                is DeviceFlowState.Failed -> finish(SignInUiState.Error(flowState.error.toReason()))
            }
        }
    }

    /** The signed-in account the first time it is asked for, then null (onSignedIn fires once per ViewModel). */
    internal fun takeSuccess(): Account? {
        val success = (mutableState.value as? SignInUiState.Success)?.takeUnless { successReported }
        if (success != null) successReported = true
        return success?.account
    }

    @Suppress("TooGenericExceptionCaught") // zxing throws WriterException/IllegalArgumentException.
    private fun encodeOrNull(content: String): QrMatrix? = try {
        qrEncoder.encode(content)
    } catch (_: Exception) {
        null
    }

    private fun finish(terminal: SignInUiState) {
        finished = true
        mutableState.value = terminal
    }

    private suspend fun showCode(awaiting: DeviceFlowState.AwaitingUser) {
        // Oversized/unencodable content: fall back to the (short, validated) verification URL.
        // Neither encodes: fail the whole attempt (stops polling) → Error(Unknown) in collect().
        val qr = encodeOrNull(awaiting.qrContent) ?: encodeOrNull(awaiting.verificationUrl)
            ?: error("QR encoding failed")
        while (true) {
            val remaining = (awaiting.expiresAt - clock.now()).coerceAtLeast(Duration.ZERO)
            mutableState.value = SignInUiState.ShowCode(
                awaiting.userCode,
                awaiting.verificationUrl,
                qr,
                remaining,
                awaiting.connectionProblem,
            )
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
