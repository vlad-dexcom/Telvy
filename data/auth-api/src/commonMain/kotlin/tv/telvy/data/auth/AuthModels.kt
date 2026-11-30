package tv.telvy.data.auth

import tv.telvy.core.common.AppError
import tv.telvy.core.common.Redactor
import tv.telvy.core.model.Account
import kotlin.time.Instant

public enum class AccountStatus {
    SignedIn,

    /**
     * Refresh token rejected (invalid_grant), missing or corrupted: credentials were deleted, user must sign in again.
     */
    ReauthRequired,
}

public data class AuthAccount(val account: Account, val status: AccountStatus)

public sealed interface AuthError {
    /** No secure backend (e.g. Linux without Secret Service): sign-in refused, nothing was requested or stored. */
    public data object SecureStorageUnavailable : AuthError

    /** The account limit (10) is reached. */
    public data object TooManyAccounts : AuthError

    /** `expires_in` elapsed or `expired_token`. */
    public data object CodeExpired : AuthError

    /** The user declined (`access_denied`). */
    public data object AccessDenied : AuthError

    /** Google rejected the embedded client (invalid_client / unauthorized_client) — needs an app update. */
    public data object ClientRejected : AuthError

    public data class Network(val error: AppError) : AuthError

    /** Malformed/unexpected response; [message] never contains a response body or secret. */
    public data class Protocol(val message: String) : AuthError
}

public sealed interface DeviceFlowState {
    public data object RequestingCode : DeviceFlowState

    public data class AwaitingUser(
        val userCode: String,
        /** Validated https URL on google.com / youtube.com (see AC-9); shown as text. */
        val verificationUrl: String,
        /** Encoded into the QR code: verification_uri_complete if valid, else [verificationUrl]. */
        val qrContent: String,
        val expiresAt: Instant,
        /** The last polls failed with network errors; polling continues until the code expires. */
        val connectionProblem: Boolean = false,
    ) : DeviceFlowState {
        // The user code is short-lived but still grants sign-in to whoever enters it first: keep it out of logs.
        override fun toString(): String = "AwaitingUser(userCode=${Redactor.MASK}, verificationUrl=$verificationUrl, " +
            "qrContent=${Redactor.MASK}, expiresAt=$expiresAt, connectionProblem=$connectionProblem)"
    }

    public data class SignedIn(val account: Account) : DeviceFlowState

    public data class Failed(val error: AuthError) : DeviceFlowState
}

/** Whether [AuthRepository.accounts]/[AuthRepository.activeAccount] reflect the stored state yet (library §3.9). */
public enum class AuthLoadState {
    /** Accounts are being read from SecureStorage; accounts/activeAccount are not meaningful yet. */
    Loading,

    /** accounts/activeAccount reflect the stored state (possibly none). */
    Loaded,

    /** SecureStorage is unavailable or loading failed: no accounts this process; stored accounts are unknown. */
    StorageUnavailable,
}
