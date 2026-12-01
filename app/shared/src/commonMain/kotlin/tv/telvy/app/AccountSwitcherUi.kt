package tv.telvy.app

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.navigation.SignInRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.navigateToTopLevel
import tv.telvy.core.ui.component.ModalStack
import tv.telvy.feature.auth.AccountEntryState
import tv.telvy.feature.auth.AccountSwitchNotice
import tv.telvy.feature.auth.AccountSwitcherEvent
import tv.telvy.feature.auth.AccountSwitcherSheet
import tv.telvy.feature.auth.AccountSwitcherViewModel
import tv.telvy.feature.settings.SettingsSection

/** A one-shot Settings section request ("Manage accounts", account-switcher §3.3), consumed by the Settings screen. */
@Stable
internal class SettingsRequests {
    var section: SettingsSection? by mutableStateOf(null)
}

internal val LocalSettingsRequests: ProvidableCompositionLocal<SettingsRequests> =
    staticCompositionLocalOf { SettingsRequests() }

/**
 * The account switcher of one window (account-switcher §3.2): the root view model, whether the picker is open and
 * the account entry's focus requester (focus returns there when the picker closes).
 */
@Stable
internal class AccountSwitcherUi(val viewModel: AccountSwitcherViewModel, open: MutableState<Boolean>) {
    var pickerOpen: Boolean by open
    val entryFocus: FocusRequester = FocusRequester()

    /** Set when the picker closes without navigating: focus goes back to the entry. */
    var restoreFocus: Boolean by mutableStateOf(false)

    fun close(restore: Boolean) {
        if (!pickerOpen) return
        restoreFocus = restore
        pickerOpen = false
    }
}

/** Null without a [viewModel] (phone, tests): no entry, no picker, no notice. */
@Composable
internal fun rememberAccountSwitcherUi(
    viewModel: AccountSwitcherViewModel?,
    navController: NavController,
    settings: SettingsRequests,
): AccountSwitcherUi? {
    if (viewModel == null) return null
    val open = rememberSaveable { mutableStateOf(false) }
    val ui = remember(viewModel) { AccountSwitcherUi(viewModel, open) }
    LaunchedEffect(ui) {
        viewModel.events.collect { event ->
            when (event) {
                AccountSwitcherEvent.OpenPicker -> ui.pickerOpen = true
                AccountSwitcherEvent.ClosePicker -> ui.close(restore = true)
                AccountSwitcherEvent.OpenSignIn -> {
                    ui.close(restore = false)
                    navController.navigate(SignInRoute) { launchSingleTop = true }
                }
                AccountSwitcherEvent.OpenAccountSettings -> {
                    ui.close(restore = false)
                    settings.section = SettingsSection.Accounts
                    navController.navigateToTopLevel(TopLevelDestination.Settings)
                }
            }
        }
    }
    LaunchedEffect(ui.pickerOpen) {
        if (!ui.pickerOpen && ui.restoreFocus) {
            // After the sheet left the composition (its focus went with it).
            withFrameNanos { }
            ui.restoreFocus = false
            runCatching { ui.entryFocus.requestFocus() }
        }
    }
    return ui
}

/** The entry's state for [TopLevelNavigation]; null without a switcher. */
@Composable
internal fun AccountSwitcherUi?.entryState(): AccountEntryState? =
    this?.viewModel?.entry?.collectAsState()?.value

/** Entry actions ignore every input while any modal layer is shown (AC-24). */
internal fun AccountSwitcherUi.onEntryClick(modals: ModalStack) {
    if (!modals.isOpen) viewModel.cycle()
}

internal fun AccountSwitcherUi.onEntryMenu(modals: ModalStack) {
    if (!modals.isOpen) pickerOpen = true
}

/**
 * The picker (while open) and the switch notice above the chrome (account-switcher §3.2). The notice is drawn only
 * with the chrome: on TV at the content's top start after the drawer column, on Desktop at the content's top end; it
 * never takes focus and is not a modal layer.
 */
@Composable
internal fun BoxScope.AccountSwitcherLayers(ui: AccountSwitcherUi, deviceType: DeviceType, chromeShown: Boolean) {
    val notice by ui.viewModel.notice.collectAsState()
    if (chromeShown) {
        val padding = LocalAdaptiveInfo.current.contentPadding
        val spacing = TelvyTheme.spacing
        val modifier = if (deviceType == DeviceType.Tv) {
            Modifier
                .align(Alignment.TopStart)
                .padding(
                    start = padding.calculateStartPadding(LocalLayoutDirection.current) + DrawerCollapsedWidth +
                        spacing.m,
                    top = padding.calculateTopPadding() + spacing.m,
                )
        } else {
            Modifier.align(Alignment.TopEnd).padding(top = spacing.m, end = spacing.m)
        }
        AccountSwitchNotice(notice, modifier.widthIn(max = NoticeMaxWidth))
    }
    if (ui.pickerOpen) AccountSwitcherSheet(ui.viewModel, onDismissRequest = { ui.close(restore = true) })
}

private val NoticeMaxWidth = 480.dp
