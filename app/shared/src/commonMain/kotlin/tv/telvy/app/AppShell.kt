package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import tv.telvy.core.designsystem.adaptive.AdaptiveScaffold
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.LocalSafeContentPadding
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.navigation.RemoteSenderControlRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.currentTopLevelDestinationAsState
import tv.telvy.core.navigation.isFullWindow
import tv.telvy.core.navigation.navigateToTopLevel
import tv.telvy.core.navigation.topLevelDestination
import tv.telvy.core.ui.component.LocalModalOpen
import tv.telvy.core.ui.component.LocalNavigationFocus
import tv.telvy.feature.remote.sender.RemoteSenderMiniController
import tv.telvy.feature.remote.sender.RemoteSenderMiniControllerHeight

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
        // The container never pads (app-shells §3.2a): destinations apply the safe area as contentPadding.
        val safeArea = remember { SafeAreaPadding() }
        NavHostContainer(
            focusRequester = contentFocus.requester,
            onFocusChanged = { contentFocus.hasFocus = it },
        ) {
            Box(Modifier.bannerPadding(padding, safeArea)) {
                AppUpdateBanner(navController)
            }
            CompositionLocalProvider(LocalSafeContentPadding provides safeArea.below(padding)) {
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
    // TV (navigation-restyle §3.8, §7 decision 13): launch focus is in the content, the drawer stays collapsed.
    var focusNavigationOnStart by rememberSaveable { mutableStateOf(deviceType == DeviceType.Desktop) }
    val tv = deviceType == DeviceType.Tv
    val senderUi = LocalSenderUi.current
    // TV only: Home skips its initial focus once the user moved into the drawer (LocalNavigationFocus).
    val navigationFocus = remember { mutableStateOf(false) }
    val awaitShown: suspend (TopLevelDestination) -> Unit =
        remember(navController) { { destination -> navController.awaitShown(destination) } }
    LaunchedEffect(showChrome) { if (!showChrome) focusNavigationOnStart = false }
    when {
        showChrome -> AdaptiveScaffold(
            navigation = { layout ->
                TopLevelNavigation(
                    modifier = Modifier
                        .focusRequester(contentFocus.navigation)
                        .onFocusChanged { navigationFocus.value = it.hasFocus },
                    layout = layout,
                    selected = selected,
                    onSelect = navController::navigateToTopLevel,
                    // A destination that already focused its own initial element (Home's first card) keeps it.
                    focusSelectedOnStart = if (focusNavigationOnStart) {
                        { !contentFocus.hasFocus }
                    } else {
                        null
                    },
                    collapsible = tv,
                    contentFocusRequester = contentFocus.requester,
                    account = account,
                    onAccountClick = { accounts?.onEntryClick(modals) },
                    onAccountMenu = { accounts?.onEntryMenu(modals) },
                    accountFocusRequester = accounts?.entryFocus,
                    awaitShown = awaitShown,
                    appHasFocus = { contentFocus.appHasFocus },
                )
            },
            // Edge-to-edge on Android: keep the navigation and content clear of system bars/cutouts.
            modifier = modifier.fillMaxSize().safeDrawingPadding(),
            content = when {
                tv -> { padding ->
                    CompositionLocalProvider(LocalNavigationFocus provides navigationFocus) { navHost(padding) }
                }
                senderUi != null -> { padding -> WithMiniController(senderUi, navController, padding, navHost) }
                else -> navHost
            },
        )
        // Video runs edge to edge: no insets and no TV overscan padding.
        destination.isFullWindow() -> Box(modifier.fillMaxSize()) { navHost(PaddingValues(0.dp)) }
        else -> Box(modifier.fillMaxSize().safeDrawingPadding()) { navHost(LocalAdaptiveInfo.current.contentPadding) }
    }
}

/**
 * remote-sender §3.7 (decision Q9): the mini-controller above the phone bottom bar on top-level destinations while a
 * TV is connected. Its height (plus a gap) is added to the destination's bottom safe padding, so no content stays
 * under it; nothing changes while Idle.
 */
@Composable
private fun WithMiniController(
    ui: SenderUi,
    navController: NavController,
    padding: PaddingValues,
    navHost: @Composable (PaddingValues) -> Unit,
) {
    val state by ui.control.state.collectAsState()
    val direction = LocalLayoutDirection.current
    val spacing = TelvyTheme.spacing
    Box(Modifier.fillMaxSize()) {
        if (state.hasTv) {
            navHost(
                PaddingValues(
                    start = padding.calculateStartPadding(direction),
                    top = padding.calculateTopPadding(),
                    end = padding.calculateEndPadding(direction),
                    bottom = padding.calculateBottomPadding() + RemoteSenderMiniControllerHeight + spacing.s * 2,
                ),
            )
            RemoteSenderMiniController(
                viewModel = ui.control,
                onOpen = { navController.navigate(RemoteSenderControlRoute) { launchSingleTop = true } },
                modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(
                        start = padding.calculateStartPadding(direction) + spacing.s,
                        end = padding.calculateEndPadding(direction) + spacing.s,
                        bottom = padding.calculateBottomPadding() + spacing.s,
                    ),
            )
        } else {
            navHost(padding)
        }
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

    /** Whether anything in the app (the [FallbackFocus] root or below) holds focus; plain field. */
    var appHasFocus = false

    /** The top-level navigation's focus group: the root's Left fallback (navigation-restyle §3.8). */
    val navigation = FocusRequester()
}

/**
 * Suspends until [destination] is the current entry and its NavHost transition has finished (the entry is RESUMED
 * only then), so the destination that was left is no longer composed (navigation-restyle §3.8 select).
 */
@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun NavController.awaitShown(destination: TopLevelDestination) {
    currentBackStackEntryFlow
        .filter { it.destination.topLevelDestination() == destination }
        .flatMapLatest { it.lifecycle.currentStateFlow }
        .first { it.isAtLeast(Lifecycle.State.RESUMED) }
}
