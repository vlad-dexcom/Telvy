package tv.telvy.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyMessage
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.TelvyTheme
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
import tv.telvy.core.resources.error_unavailable_age_restricted_signed_out
import tv.telvy.core.resources.error_unavailable_age_verification_required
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
 * TelvyMessage with localizedMessage() and a decorative icon tinted `colors.error` chosen by [AppError.stateIcon]
 * (cards-and-rows-restyle §3.5); Retry hidden for non-retryable errors (Unavailable except BotCheck, AuthRequired).
 */
@Composable
public fun ErrorState(error: AppError, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    ErrorState(error, onRetry, modifier, forceCompact = false)
}

/** [forceCompact]: the card-sized inline error item of rows and grids (§3.4 S5). */
@Composable
internal fun ErrorState(error: AppError, onRetry: () -> Unit, modifier: Modifier, forceCompact: Boolean) {
    val retryable = error.isRetryable
    StateMessage(
        text = error.localizedMessage(),
        icon = error.stateIcon,
        tint = TelvyTheme.colors.error,
        actionLabel = if (retryable) stringResource(Res.string.action_retry) else null,
        onAction = if (retryable) onRetry else null,
        modifier = modifier,
        forceCompact = forceCompact,
    )
}

/** TelvyMessage with a decorative [icon] (tint `onSurfaceMuted`) above [text] (cards-and-rows-restyle §3.5). */
@Composable
public fun EmptyState(
    text: String,
    modifier: Modifier = Modifier,
    icon: TelvyIcon = TelvyIcon.Info,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    StateMessage(text, icon, TelvyTheme.colors.onSurfaceMuted, actionLabel, onAction, modifier, forceCompact = false)
}

/** Network → WifiOff; AuthRequired → Login; everything else → Error. */
public val AppError.stateIcon: TelvyIcon
    get() = when (this) {
        is AppError.Network -> TelvyIcon.WifiOff
        is AppError.AuthRequired -> TelvyIcon.Login
        else -> TelvyIcon.Error
    }

/**
 * Icon (48dp; 64dp on TV, decorative) + TelvyMessage. Compact layout when the available height is below
 * icon + 2 text lines + button (or [forceCompact]): no icon, text limited to 2 lines with ellipsis, action kept.
 */
@Suppress("LongParameterList")
@Composable
private fun StateMessage(
    text: String,
    icon: TelvyIcon,
    tint: Color,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    modifier: Modifier,
    forceCompact: Boolean,
) {
    val iconSize = if (LocalAdaptiveInfo.current.deviceType == DeviceType.Tv) 64.dp else 48.dp
    val hasAction = actionLabel != null && onAction != null
    val typography = TelvyTheme.typography
    val spacing = TelvyTheme.spacing
    val fullHeight = with(LocalDensity.current) {
        val buttonHeight = max(MinButtonHeight, typography.labelLarge.lineHeight.toPx().toDp())
        val button = if (hasAction) spacing.m + buttonHeight else 0.dp
        spacing.l * 2 + iconSize + spacing.m + typography.titleMedium.lineHeight.toPx().toDp() * 2 + button
    }
    BoxWithConstraints(modifier) {
        val compact = forceCompact || constraints.hasBoundedHeight && maxHeight < fullHeight
        if (!compact) {
            TelvyMessage(
                text = text,
                actionLabel = actionLabel,
                onAction = onAction,
                icon = { TelvyIcon(icon, contentDescription = null, size = iconSize, tint = tint) },
            )
        } else {
            Column(
                modifier = Modifier.fillMaxSize().padding(spacing.s),
                verticalArrangement = Arrangement.spacedBy(spacing.s, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                TelvyText(
                    text = text,
                    style = typography.titleMedium.copy(textAlign = TextAlign.Center),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (actionLabel != null && onAction != null) {
                    TelvyButton(onClick = onAction) { TelvyText(actionLabel, style = typography.labelLarge) }
                }
            }
        }
    }
}

private val MinButtonHeight = 40.dp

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
    UnavailableReason.AgeVerificationRequired -> Res.string.error_unavailable_age_verification_required
    UnavailableReason.AgeRestrictedSignedOut -> Res.string.error_unavailable_age_restricted_signed_out
}
