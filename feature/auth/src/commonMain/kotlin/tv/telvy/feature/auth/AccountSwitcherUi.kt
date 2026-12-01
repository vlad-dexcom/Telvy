package tv.telvy.feature.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.account_switched_to
import tv.telvy.core.resources.account_switched_to_guest
import tv.telvy.core.resources.account_switcher_loading
import tv.telvy.core.resources.account_switcher_manage
import tv.telvy.core.resources.account_switcher_switch_failed
import tv.telvy.core.resources.account_switcher_title
import tv.telvy.core.resources.settings_accounts_active
import tv.telvy.core.resources.settings_accounts_add
import tv.telvy.core.resources.settings_accounts_google_account
import tv.telvy.core.resources.settings_accounts_guest
import tv.telvy.core.resources.settings_accounts_guest_desc
import tv.telvy.core.resources.settings_accounts_limit_reached
import tv.telvy.core.resources.settings_accounts_secure_storage_unavailable
import tv.telvy.core.resources.settings_accounts_sign_in_again
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.TelvyImage
import tv.telvy.core.ui.YouTubeImagePolicy
import tv.telvy.core.ui.component.LocalModalLayer
import tv.telvy.core.ui.component.LocalModalOpen
import tv.telvy.core.ui.component.TelvyActionRow
import tv.telvy.core.ui.component.TelvyNotice
import tv.telvy.core.ui.component.TelvyRadioRow
import tv.telvy.core.ui.component.TelvySheet
import tv.telvy.core.ui.component.TelvyTone
import tv.telvy.core.ui.component.itemMenuKeyGuard

/** Test tags of the account switcher (account-switcher §3.1). */
public object AccountSwitcherTags {
    public const val SHEET: String = "account_switcher_sheet"
    public const val LOADING: String = "account_switcher_loading"
    public const val GUEST: String = "account_switcher_guest"
    public const val ADD: String = "account_switcher_add"
    public const val MANAGE: String = "account_switcher_manage"
    public const val ERROR: String = "account_switcher_error"
    public const val NOTICE: String = "account_switch_notice"
    public const val AVATAR_IMAGE: String = "account_avatar_image"
    public const val AVATAR_ICON: String = "account_avatar_icon"

    /** Rows are tagged by position, never by account ID (no identifiers in the UI tree). */
    public fun row(index: Int): String = "account_switcher_row_$index"
}

/**
 * Round avatar: [TelvyImage] of [avatarUrl] when [YouTubeImagePolicy] allows it, else the AccountCircle icon tinted
 * with [tint]. Decorative (no semantics of its own).
 */
@Composable
public fun AccountAvatar(
    avatarUrl: String?,
    size: Dp,
    modifier: Modifier = Modifier,
    tint: Color = TelvyTheme.colors.onSurfaceVariant,
) {
    val url = avatarUrl?.takeIf(YouTubeImagePolicy::isAllowed)
    if (url == null) {
        TelvyIcon(
            TelvyIcon.AccountCircle,
            contentDescription = null,
            size = size,
            tint = tint,
            modifier = modifier.testTag(AccountSwitcherTags.AVATAR_ICON),
        )
    } else {
        TelvyImage(
            thumbnails = listOf(Thumbnail(url, AvatarPixels, AvatarPixels)),
            contentDescription = null,
            modifier = modifier.size(size).testTag(AccountSwitcherTags.AVATAR_IMAGE),
            shape = CircleShape,
        )
    }
}

/**
 * The account picker as a [TelvySheet] (title "Accounts", side panel on TV/Desktop). [onDismissRequest] closes it
 * without changes. Rows act only while this sheet is the top modal layer (AC-24), and the held OK that opened it never
 * activates a row ([itemMenuKeyGuard]). Default focus: the active row, the Guest row when guest.
 */
@Composable
public fun BoxScope.AccountSwitcherSheet(
    viewModel: AccountSwitcherViewModel,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.picker.collectAsState()
    val defaultFocus = remember { FocusRequester() }
    LaunchedEffect(viewModel) { viewModel.onPickerShown() }
    // The list replaces the loading row: move focus onto the active row.
    LaunchedEffect(state.loading) { if (!state.loading) runCatching { defaultFocus.requestFocus() } }
    TelvySheet(
        title = stringResource(Res.string.account_switcher_title),
        defaultFocus = defaultFocus,
        onDismissRequest = onDismissRequest,
        modifier = modifier.itemMenuKeyGuard().testTag(AccountSwitcherTags.SHEET),
    ) {
        val stack = LocalModalOpen.current
        val layer = LocalModalLayer.current
        val act: (() -> Unit) -> Unit = { block -> if (layer == null || stack.isTop(layer)) block() }
        if (state.loading) {
            TelvyText(
                stringResource(Res.string.account_switcher_loading),
                style = TelvyTheme.typography.bodyLarge,
                color = TelvyTheme.colors.onSurfaceVariant,
                modifier = Modifier
                    .padding(TelvyTheme.spacing.s)
                    .testTag(AccountSwitcherTags.LOADING)
                    .focusRequester(defaultFocus)
                    .focusable(),
            )
            return@TelvySheet
        }
        if (state.error) {
            TelvyNotice(
                stringResource(Res.string.account_switcher_switch_failed),
                tone = TelvyTone.Error,
                liveRegion = true,
                modifier = Modifier.fillMaxWidth().testTag(AccountSwitcherTags.ERROR),
            )
        }
        PickerRows(state, viewModel, defaultFocus, act)
        Box(Modifier.fillMaxWidth().height(TelvyTheme.strokes.hairline).background(TelvyTheme.colors.outline))
        PickerActions(state, viewModel, act)
    }
}

@Composable
private fun PickerRows(
    state: AccountPickerState,
    viewModel: AccountSwitcherViewModel,
    defaultFocus: FocusRequester,
    act: (() -> Unit) -> Unit,
) {
    val avatarSize = if (LocalAdaptiveInfo.current.deviceType == DeviceType.Tv) 48.dp else 40.dp
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s)) {
        state.rows.forEachIndexed { index, row ->
            TelvyRadioRow(
                label = row.displayName?.takeIf { it.isNotBlank() }
                    ?: stringResource(Res.string.settings_accounts_google_account),
                selected = row.active,
                onClick = { act { viewModel.select(row.id) } },
                description = row.email,
                leading = { AccountAvatar(row.avatarUrl, avatarSize) },
                trailing = {
                    when {
                        row.active -> ActiveTag()
                        row.reauthRequired -> Tag(stringResource(Res.string.settings_accounts_sign_in_again))
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(AccountSwitcherTags.row(index))
                    .then(if (row.active) Modifier.focusRequester(defaultFocus) else Modifier),
            )
        }
        TelvyRadioRow(
            label = stringResource(Res.string.settings_accounts_guest),
            selected = state.guestActive,
            onClick = { act { viewModel.selectGuest() } },
            description = stringResource(Res.string.settings_accounts_guest_desc),
            leading = { AccountAvatar(null, avatarSize) },
            trailing = { if (state.guestActive) ActiveTag() },
            modifier = Modifier
                .fillMaxWidth()
                .testTag(AccountSwitcherTags.GUEST)
                .then(if (state.guestActive) Modifier.focusRequester(defaultFocus) else Modifier),
        )
    }
}

@Composable
private fun PickerActions(state: AccountPickerState, viewModel: AccountSwitcherViewModel, act: (() -> Unit) -> Unit) {
    val reason = when {
        state.storageUnavailable -> stringResource(Res.string.settings_accounts_secure_storage_unavailable)
        !state.canAddAccount -> stringResource(Res.string.settings_accounts_limit_reached)
        else -> null
    }
    TelvyActionRow(
        label = stringResource(Res.string.settings_accounts_add),
        onClick = { act { viewModel.addAccount() } },
        description = reason,
        enabled = state.canAddAccount,
        leading = { TelvyIcon(TelvyIcon.PersonAdd, contentDescription = null) },
        modifier = Modifier.fillMaxWidth().testTag(AccountSwitcherTags.ADD),
    )
    TelvyActionRow(
        label = stringResource(Res.string.account_switcher_manage),
        onClick = { act { viewModel.manageAccounts() } },
        leading = { TelvyIcon(TelvyIcon.Settings, contentDescription = null) },
        modifier = Modifier.fillMaxWidth().testTag(AccountSwitcherTags.MANAGE),
    )
}

@Composable
private fun ActiveTag() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Tag(stringResource(Res.string.settings_accounts_active))
        TelvyIcon(TelvyIcon.Check, contentDescription = null, tint = TelvyTheme.colors.primary)
    }
}

@Composable
private fun Tag(text: String) {
    TelvyText(
        text,
        style = TelvyTheme.typography.labelLarge,
        color = TelvyTheme.colors.onSurfaceVariant,
        modifier = Modifier.padding(end = TelvyTheme.spacing.xs),
    )
}

/**
 * The switch notice as a polite live-region [TelvyNotice] (§3.6 rule 5): the display name only, never the e-mail.
 * Draws nothing when [notice] is null; never focusable and never a modal layer.
 */
@Composable
public fun AccountSwitchNotice(notice: SwitchNotice?, modifier: Modifier = Modifier) {
    if (notice == null) return
    val text = when (notice) {
        is SwitchNotice.Switched -> stringResource(
            Res.string.account_switched_to,
            notice.displayName?.takeIf { it.isNotBlank() }
                ?: stringResource(Res.string.settings_accounts_google_account),
        )
        SwitchNotice.SwitchedToGuest -> stringResource(Res.string.account_switched_to_guest)
        SwitchNotice.Failed -> stringResource(Res.string.account_switcher_switch_failed)
    }
    TelvyNotice(
        text,
        tone = if (notice == SwitchNotice.Failed) TelvyTone.Error else TelvyTone.Info,
        icon = if (notice == SwitchNotice.Failed) null else TelvyIcon.AccountCircle,
        liveRegion = true,
        modifier = modifier.testTag(AccountSwitcherTags.NOTICE),
    )
}

/** Pixel size passed to the image loader for an avatar (the largest drawn avatar is 48 dp on TV). */
private const val AvatarPixels = 176
