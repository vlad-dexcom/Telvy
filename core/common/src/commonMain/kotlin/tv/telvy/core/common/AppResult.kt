package tv.telvy.core.common

import kotlin.coroutines.cancellation.CancellationException

/** Error model shared by all layers. [message] must never contain secrets; it may be logged. */
public sealed interface AppError {
    public val message: String

    public data class Network(override val message: String, val cause: Throwable? = null) : AppError

    public data class Http(val status: Int, override val message: String) : AppError

    public data class Security(override val message: String, val cause: Throwable? = null) : AppError

    public data class Storage(override val message: String, val cause: Throwable? = null) : AppError

    public data class Unknown(override val message: String, val cause: Throwable? = null) : AppError

    /** The content exists in some form but cannot be shown/played for [reason]. */
    public data class Unavailable(val reason: UnavailableReason, override val message: String) : AppError

    /** A response could not be parsed (unexpected format, malformed input). */
    public data class Parsing(override val message: String, val cause: Throwable? = null) : AppError

    /** The call needs a signed-in Google account (show the sign-in prompt); nothing was returned as account data. */
    public data class AuthRequired(val reason: AuthRequiredReason, override val message: String) : AppError
}

public enum class AuthRequiredReason {
    /** No active account (guest), or the active account changed or was signed out during the call. */
    NotSignedIn,

    /** Refresh token rejected (auth TokenResult.ReauthRequired) or 401 persisted after one refresh-and-retry. */
    ReauthRequired,

    /** SecureStorage unavailable (auth TokenResult.SecureStorageUnavailable). */
    SecureStorageUnavailable,
}

public enum class UnavailableReason {
    NotFound,
    Private,
    AgeRestricted,
    GeoRestricted,
    Paid,
    AccountTerminated,
    BotCheck,
    Unsupported,

    /** The signed-in account isn't age-verified on YouTube, so an age-restricted video stays refused. */
    AgeVerificationRequired,

    /** A guest opened an age-restricted video; signing in can make it play (signed-in-streams §3.6). */
    AgeRestrictedSignedOut,
}

public sealed interface AppResult<out T> {
    public data class Success<out T>(val value: T) : AppResult<T>

    public data class Failure(val error: AppError) : AppResult<Nothing>
}

public inline fun <T, R> AppResult<T>.map(transform: (T) -> R): AppResult<R> = when (this) {
    is AppResult.Success -> AppResult.Success(transform(value))
    is AppResult.Failure -> this
}

public inline fun <T, R> AppResult<T>.flatMap(transform: (T) -> AppResult<R>): AppResult<R> = when (this) {
    is AppResult.Success -> transform(value)
    is AppResult.Failure -> this
}

public fun <T> AppResult<T>.getOrNull(): T? = (this as? AppResult.Success)?.value

/** Runs [block]; CancellationException is rethrown, other throwables become Failure(mapError(it)). */
@Suppress("TooGenericExceptionCaught")
public suspend inline fun <T> appResultOf(
    noinline mapError: (Throwable) -> AppError = { AppError.Unknown(it.message.orEmpty(), it) },
    crossinline block: suspend () -> T,
): AppResult<T> = try {
    AppResult.Success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    AppResult.Failure(mapError(e))
}
