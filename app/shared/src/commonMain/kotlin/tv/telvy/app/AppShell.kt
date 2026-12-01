package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import tv.telvy.core.designsystem.adaptive.AdaptiveScaffold
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.currentTopLevelDestinationAsState
import tv.telvy.core.navigation.isFullWindow
import tv.telvy.core.navigation.navigateToTopLevel
import tv.telvy.core.ui.component.LocalModalOpen

// The parts of TelvyAppContent (TelvyApp.kt): NavHost, chrome and root key handlers.

/**
 * Movable: a layout switch (e.g. phone rotation across 600dp moves between AdaptiveScaffold's Column and Row) must
 * move the NavHost, not recreate it, or every rememberSaveable in its destinations would be lost.
 */
@Composable
internal fun rememberNavHost(
    navController: NavHostController,
    contentFocus: ContentFocus,
    destinations: NavGraphBuilder.() -> Unit,
): @Composable (PaddingValues) -> Unit = remember(navController) {
    movableContentOf { padding: PaddingValues ->
        // Home pads its own foreground (continue-watching §3.8).
        val home = navController.currentBackStackEntryAsState().value?.destination?.hasRoute<HomeRoute>() == true
        val homePadding = remember { HomePadding() }
        NavHostContainer(
            padding = if (home) PaddingValues(0.dp) else padding,
            focusRequester = contentFocus.requester,
            onFocusChanged = { contentFocus.hasFocus = it },
        ) {
            Box(if (home) Modifier.homeBannerPadding(padding, homePadding) else Modifier) {
                AppUpdateBanner(navController)
            }
            CompositionLocalProvider(
                LocalHomeContentPadding provides if (home) homePadding.below(padding) else PaddingValues(0.dp),
            ) {
                NavHost(
                    navController = navController,
                    startDestination = TopLevelDestination.Start.route,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    builder = destinations,
                )
            }
        }
    }
}

/**
 * features-public §3.1: the top-level navigation around [navHost] on top-level destinations, else the bare host.
 * [accounts] adds the account entry (account-switcher §3.2).
 */
@Suppress("LongParameterList") // The shell's state holders; [accounts] is optional (phone, tests).
@Composable
internal fun AppChrome(
    modifier: Modifier,
    deviceType: DeviceType,
    navController: NavHostController,
    contentFocus: ContentFocus,
    navHost: @Composable (PaddingValues) -> Unit,
    accounts: AccountSwitcherUi? = null,
) {
    val selected by navController.currentTopLevelDestinationAsState()
    val modals = LocalModalOpen.current
    val account = accounts.entryState()
    val entry by navController.currentBackStackEntryAsState()
    val destination = entry?.destination
    // Chrome only on top-level destinations (and before the first entry exists).
    val showChrome = destination == null || selected != null
    // Initial focus on the selected item only once: returning from a detail route must not steal focus from
    // the destination, whose rows restore their own focus.
    var focusNavigationOnStart by rememberSaveable { mutableStateOf(deviceType != DeviceType.Phone) }
    LaunchedEffect(showChrome) { if (!showChrome) focusNavigationOnStart = false }
    when {
        showChrome -> AdaptiveScaffold(
            navigation = { layout ->
                TopLevelNavigation(
                    layout = layout,
                    selected = selected,
                    onSelect = navController::navigateToTopLevel,
                    // A destination that already focused its own initial element (Home's first card) keeps it.
                    focusSelectedOnStart = if (focusNavigationOnStart) {
                        { !contentFocus.hasFocus }
                    } else {
                        null
                    },
                    collapsible = deviceType == DeviceType.Tv,
                    contentFocusRequester = contentFocus.requester,
                    account = account,
                    onAccountClick = { accounts?.onEntryClick(modals) },
                    onAccountMenu = { accounts?.onEntryMenu(modals) },
                    accountFocusRequester = accounts?.entryFocus,
                )
            },
            // Edge-to-edge on Android: keep the navigation and content clear of system bars/cutouts.
            modifier = modifier.fillMaxSize().safeDrawingPadding(),
            content = navHost,
        )
        // Video runs edge to edge: no insets and no TV overscan padding.
        destination.isFullWindow() -> Box(modifier.fillMaxSize()) { navHost(PaddingValues(0.dp)) }
        else -> Box(modifier.fillMaxSize().safeDrawingPadding()) { navHost(LocalAdaptiveInfo.current.contentPadding) }
    }
}

/**
 * Root key handlers. Back keys no focused child consumed pop the back stack: without this, Compose on Android uses an
 * unconsumed remote Back to move focus out of nested focus groups first, so leaving a detail screen took several
 * presses. voice-search §3.4: remote search/voice keys; normal Desktop keyboards have none, so nothing is mapped there.
 */
@Composable
internal fun RootKeys(navController: NavHostController, deviceType: DeviceType, content: @Composable () -> Unit) {
    val backKeys = if (deviceType == DeviceType.Desktop) DesktopBackKeys else RemoteBackKeys
    if (deviceType == DeviceType.Desktop) {
        EscapeToBack(navController, backKeys, content)
    } else {
        SearchKeysToVoice(navController) { EscapeToBack(navController, backKeys, content) }
    }
}

/**
 * Whether the NavHost content holds focus; plain field, read by [TopLevelNavigation]'s start focus. [requester] is
 * the target of Right from the vertical navigation (navigation-restyle §3.5).
 */
internal class ContentFocus {
    var hasFocus = false
    val requester = FocusRequester()
}
