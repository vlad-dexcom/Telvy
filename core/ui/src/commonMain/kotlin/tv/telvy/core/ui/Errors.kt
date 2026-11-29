package tv.telvy.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.designsystem.component.TelvyMessage
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_retry
import tv.telvy.core.resources.error_auth_reauth
import tv.telvy.core.resources.error_auth_required
import tv.telvy.core.resources.error_auth_secure_storage
import tv.telvy.core.resources.error_generic
import tv.telvy.core.resources.error_http
import tv.telvy.core.resources.error_network
import tv.telvy.core.resources.error_parsing
import tv.telvy.core.resources.error_security
import tv.telvy.core.resources.error_storage
import tv.telvy.core.resources.error_unavailable_account_terminated
import tv.telvy.core.resources.error_unavailable_age_restricted
import tv.telvy.core.resources.error_unavailable_bot_check
import tv.telvy.core.resources.error_unavailable_geo_restricted
import tv.telvy.core.resources.error_unavailable_not_found
import tv.telvy.core.resources.error_unavailable_paid
import tv.telvy.core.resources.error_unavailable_private
import tv.telvy.core.resources.error_unavailable_unsupported

/**
 * Localized text for an AppError (one string per AppError type and per UnavailableReason). Never shows
 * AppError.message (it is developer text, possibly English, possibly technical).
 */
@Composable
public fun AppError.localizedMessage(): String = stringResource(messageResource())

/**
 * False for [AppError.Unavailable] except [UnavailableReason.BotCheck], and for [AppError.AuthRequired] (retrying
 * cannot help: the user has to sign in); true otherwise.
 */
public val AppError.isRetryable: Boolean
    get() = when (this) {
        is AppError.Unavailable -> reason == UnavailableReason.BotCheck
        is AppError.AuthRequired -> false
        else -> true
    }

/**
 * TelvyMessage with localizedMessage(); Retry hidden for non-retryable errors (Unavailable except BotCheck,
 * AuthRequired).
 */
@Composable
public fun ErrorState(error: AppError, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val retryable = error.isRetryable
    TelvyMessage(
        text = error.localizedMessage(),
        modifier = modifier,
        actionLabel = if (retryable) stringResource(Res.string.action_retry) else null,
        onAction = if (retryable) onRetry else null,
    )
}

/**
 * Route-argument guard (features-public AC-6): shows [content] for a valid [value], otherwise the localized
 * "not found" error without Retry, so no data request is made for invalid input.
 */
@Composable
public fun <T : Any> ValidArgument(value: T?, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
    if (value != null) {
        content(value)
    } else {
        ErrorState(error = NotFound, onRetry = {}, modifier = modifier)
    }
}

private val NotFound = AppError.Unavailable(UnavailableReason.NotFound, "Invalid route argument")

internal fun AppError.messageResource(): StringResource = when (this) {
    is AppError.Network -> Res.string.error_network
    is AppError.Http -> Res.string.error_http
    is AppError.Security -> Res.string.error_security
    is AppError.Storage -> Res.string.error_storage
    is AppError.Unknown -> Res.string.error_generic
    is AppError.Parsing -> Res.string.error_parsing
    is AppError.Unavailable -> reason.messageResource()
    is AppError.AuthRequired -> reason.messageResource()
}

private fun AuthRequiredReason.messageResource(): StringResource = when (this) {
    AuthRequiredReason.NotSignedIn -> Res.string.error_auth_required
    AuthRequiredReason.ReauthRequired -> Res.string.error_auth_reauth
    AuthRequiredReason.SecureStorageUnavailable -> Res.string.error_auth_secure_storage
}

private fun UnavailableReason.messageResource(): StringResource = when (this) {
    UnavailableReason.NotFound -> Res.string.error_unavailable_not_found
    UnavailableReason.Private -> Res.string.error_unavailable_private
    UnavailableReason.AgeRestricted -> Res.string.error_unavailable_age_restricted
    UnavailableReason.GeoRestricted -> Res.string.error_unavailable_geo_restricted
    UnavailableReason.Paid -> Res.string.error_unavailable_paid
    UnavailableReason.AccountTerminated -> Res.string.error_unavailable_account_terminated
    UnavailableReason.BotCheck -> Res.string.error_unavailable_bot_check
    UnavailableReason.Unsupported -> Res.string.error_unavailable_unsupported
}
