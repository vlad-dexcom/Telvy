package tv.telvy.data.auth

import io.ktor.http.URLProtocol
import io.ktor.http.Url
import kotlinx.coroutines.delay
import tv.telvy.core.security.Secret
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/** Steps 2–3 of the device flow (RFC 8628): request a code, show it, poll until the user answers. */
internal class DeviceAuthorization(private val api: OAuthApi, private val clock: Clock) {
    sealed interface Outcome {
        class Authorized(val tokens: OAuthTokens, val refreshToken: Secret) : Outcome {
            override fun toString(): String = "Authorized"
        }

        data class Failed(val error: AuthError) : Outcome
    }

    @Suppress("ReturnCount") // One early return per failure kind of the code request.
    suspend fun run(onAwaitingUser: suspend (DeviceFlowState.AwaitingUser) -> Unit): Outcome {
        val code = when (val result = api.requestDeviceCode()) {
            is OAuthResult.Ok -> result.value
            is OAuthResult.Error -> return Outcome.Failed(errorFor(result.code))
            is OAuthResult.Transient -> return Outcome.Failed(AuthError.Network(result.error))
            is OAuthResult.Malformed -> return Outcome.Failed(AuthError.Protocol(result.message))
        }
        val verificationUrl = code.verificationUrl?.takeIf(::isValidVerificationUrl) ?: FALLBACK_VERIFICATION_URL
        val awaiting = DeviceFlowState.AwaitingUser(
            userCode = code.userCode,
            verificationUrl = verificationUrl,
            qrContent = code.verificationUriComplete?.takeIf(::isValidVerificationUrl) ?: verificationUrl,
            expiresAt = clock.now() + code.expiresIn,
        )
        onAwaitingUser(awaiting)
        return poll(code, awaiting, onAwaitingUser)
    }

    /**
     * Transient failures never end the flow while the code is valid: on Android the process loses network while the
     * user is in the browser (background network restriction), and the answer must still be picked up on return.
     * After [CONNECTION_PROBLEM_THRESHOLD] in a row the code is re-emitted with `connectionProblem = true`, and again
     * with `false` once the token endpoint answers.
     */
    @Suppress("CyclomaticComplexMethod", "ReturnCount") // The RFC 8628 polling state machine.
    private suspend fun poll(
        code: DeviceCode,
        awaiting: DeviceFlowState.AwaitingUser,
        onAwaitingUser: suspend (DeviceFlowState.AwaitingUser) -> Unit,
    ): Outcome {
        var interval = code.interval
        var consecutiveFailures = 0
        var reported = false
        suspend fun report(problem: Boolean) {
            if (problem != reported) {
                reported = problem
                onAwaitingUser(awaiting.copy(connectionProblem = problem))
            }
        }
        while (true) {
            if (clock.now() >= awaiting.expiresAt) return Outcome.Failed(AuthError.CodeExpired)
            // Never sleep past the expiry, so CodeExpired is reported when the countdown reaches 0:00.
            delay(minOf(interval, awaiting.expiresAt - clock.now()))
            if (clock.now() >= awaiting.expiresAt) return Outcome.Failed(AuthError.CodeExpired)
            when (val result = api.pollToken(code.deviceCode)) {
                is OAuthResult.Ok -> return authorized(result.value)
                is OAuthResult.Transient -> {
                    consecutiveFailures++
                    if (consecutiveFailures >= CONNECTION_PROBLEM_THRESHOLD) report(problem = true)
                }
                is OAuthResult.Malformed -> return Outcome.Failed(AuthError.Protocol(result.message))
                is OAuthResult.Error -> {
                    consecutiveFailures = 0
                    when (result.code) {
                        PENDING -> report(problem = false)
                        SLOW_DOWN -> {
                            interval += SLOW_DOWN_STEP
                            report(problem = false)
                        }
                        else -> return Outcome.Failed(errorFor(result.code))
                    }
                }
            }
        }
    }

    private fun authorized(tokens: OAuthTokens): Outcome {
        val refresh = tokens.refreshToken
            ?: return Outcome.Failed(AuthError.Protocol("Token response without refresh_token"))
        return Outcome.Authorized(tokens, refresh)
    }

    companion object {
        const val FALLBACK_VERIFICATION_URL = "https://www.google.com/device"
        const val MAX_URL_LENGTH = 512
        private const val CONNECTION_PROBLEM_THRESHOLD = 3
        private const val HTTPS_PORT = 443
        private const val PENDING = "authorization_pending"
        private const val SLOW_DOWN = "slow_down"
        private val SLOW_DOWN_STEP = 5.seconds
        private val verificationHosts = setOf("google.com", "www.google.com", "youtube.com", "www.youtube.com")
        private val errorCode = Regex("[a-z_]{1,64}")

        /**
         * AC-9: https on the default port, no user info, host exactly one of [verificationHosts], at most
         * [MAX_URL_LENGTH] characters (always fits a QR code). Unparseable input is invalid, never an exception.
         */
        // Ktor throws URLParserException (an IllegalStateException) and others for malformed input.
        @Suppress("TooGenericExceptionCaught", "ReturnCount")
        fun isValidVerificationUrl(value: String): Boolean {
            if (value.length > MAX_URL_LENGTH) return false
            val url = try {
                Url(value)
            } catch (_: Exception) {
                return false
            }
            return value.startsWith("https://", ignoreCase = true) &&
                url.protocol == URLProtocol.HTTPS &&
                url.port == HTTPS_PORT &&
                url.user == null &&
                url.host.lowercase() in verificationHosts
        }

        fun errorFor(code: String): AuthError = when (code) {
            "access_denied" -> AuthError.AccessDenied
            "expired_token" -> AuthError.CodeExpired
            "invalid_client", "unauthorized_client" -> AuthError.ClientRejected
            // Only a well-formed error identifier is echoed; never free text from the response.
            else -> AuthError.Protocol("OAuth error: ${code.takeIf(errorCode::matches) ?: "unrecognized"}")
        }
    }
}
