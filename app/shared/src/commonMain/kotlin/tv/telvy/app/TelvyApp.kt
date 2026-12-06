package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import org.koin.mp.KoinPlatform
import tv.telvy.core.common.Log
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.rememberDeviceType
import tv.telvy.core.designsystem.focus.DpadDirection
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.ChannelRoute
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.LibraryRoute
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.PlaylistRoute
import tv.telvy.core.navigation.SearchRoute
import tv.telvy.core.navigation.SignInRoute
import tv.telvy.core.navigation.UpdateRoute
import tv.telvy.core.navigation.VideoRoute
import tv.telvy.core.navigation.currentTopLevelDestinationAsState
import tv.telvy.core.navigation.openPlayer
import tv.telvy.core.navigation.openVideo
import tv.telvy.core.navigation.videoIdOrNull
import tv.telvy.core.ui.LocalVideoBranding
import tv.telvy.core.ui.ValidArgument
import tv.telvy.core.ui.VideoBrandingProvider
import tv.telvy.core.ui.component.LocalModalOpen
import tv.telvy.core.ui.component.LocalScreenBack
import tv.telvy.core.ui.component.ModalStack
import tv.telvy.core.ui.component.ScreenBackHandlers
import tv.telvy.feature.auth.AccountSwitcherViewModel
import tv.telvy.feature.auth.SignInScreen
import tv.telvy.feature.auth.SignInViewModel
import tv.telvy.feature.home.HomeScreen
import tv.telvy.feature.home.HomeViewModel
import tv.telvy.feature.library.LibraryScreen
import tv.telvy.feature.library.LibraryViewModel
import tv.telvy.feature.search.SearchScreen
import tv.telvy.feature.search.SearchViewModel
import tv.telvy.feature.update.UpdateBanner
import tv.telvy.feature.update.UpdateScreen
import tv.telvy.feature.update.UpdateViewModel
import tv.telvy.feature.video.VideoScreen
import tv.telvy.feature.video.VideoViewModel

/**
 * Root composable of both apps: TelvyRoot(deviceType) { AdaptiveScaffold(navigation = top-level navigation) {
 * NavHost(startDestination = HomeRoute) } }. Resolves dependencies with koinInject()/koinViewModel(), so a
 * Koin application must be started before composition. Runs the startup update auto-check once per app start.
 */
@Composable
public fun TelvyApp(
    modifier: Modifier = Modifier,
    deviceType: DeviceType = rememberDeviceType(),
    navController: NavHostController = rememberNavController(),
) {
    val updates = koinViewModel<UpdateViewModel>()
    // account-switcher §3.2: one switcher per window, on TV and Desktop only (§7 decision 1: none on the phone).
    val accountSwitcher = if (deviceType == DeviceType.Phone) null else koinViewModel<AccountSwitcherViewModel>()
    LaunchedEffect(updates) { updates.checkAutomatically() }
    // Coil singleton (features-public §3.10): YouTube-host allow-list on a dedicated plain client. Resolved lazily
    // on the first image request (no Koin lookup while composing).
    setSingletonImageLoaderFactory { KoinPlatform.getKoin().get<ImageLoader>() }
    // third-party §3.6.3: DeArrow branding for cards, the video header and the player overlay. Resolving it creates
    // no HttpClient (the DeArrow client is built on its first request).
    // remote-sender §3.7–§3.9: the phone's sender UI (null on TV and Desktop).
    val senderUi = rememberSenderUi(deviceType)
    CompositionLocalProvider(
        LocalVideoBranding provides koinInject<VideoBrandingProvider>(),
        LocalSenderUi provides senderUi,
    ) {
        TelvyAppContent(
            modifier,
            deviceType,
            navController,
            // remote-control §3.9: the pairing prompt and connection notice above the NavHost (receivers only);
            // remote-sender §3.7: the sender's sheets and notices (phones only).
            overlay = {
                RemoteOverlays(navController)
                SenderOverlays(navController)
            },
            accountSwitcher = accountSwitcher,
        ) { appDestinations(navController) }
    }
    ExternalRequestsEffect(navController)
}

/**
 * [TelvyApp] with the [destinations] of its NavHost as a parameter (tests use stateful destinations). A non-null
 * [accountSwitcher] adds the account entry, picker and switch notice (account-switcher §3.2).
 */
@Suppress("LongParameterList") // The app shell's inputs; tests set each of them.
@Composable
internal fun TelvyAppContent(
    modifier: Modifier,
    deviceType: DeviceType,
    navController: NavHostController,
    overlay: @Composable () -> Unit = {},
    accountSwitcher: AccountSwitcherViewModel? = null,
    destinations: NavGraphBuilder.() -> Unit,
) {
    // Updated synchronously by focus events (no snapshot): the side menu's start focus reads it in the same frame.
    val contentFocus = remember { ContentFocus() }
    val navHost = rememberNavHost(navController, contentFocus, destinations)
    // screens-restyle §3.1: shown TelvyDialogs/TelvySheets; the root key handlers below ignore keys while one is open.
    val modals = remember { ModalStack() }
    // screens-restyle §3.1 "Platform Back": screen Back steps that run before the NavHost pops.
    val screenBack = remember { ScreenBackHandlers() }
    val backPress = remember { BackPressTracker() }
    // A NavHost pop by the platform back callback during a held Back key press counts as the platform acting on it.
    DisposableEffect(navController) {
        val listener = NavController.OnDestinationChangedListener { _, _, _ -> backPress.onPlatformBack() }
        navController.addOnDestinationChangedListener(listener)
        onDispose { navController.removeOnDestinationChangedListener(listener) }
    }
    val settingsRequests = remember { SettingsRequests() }
    CompositionLocalProvider(
        LocalModalOpen provides modals,
        LocalScreenBack provides screenBack,
        LocalSettingsRequests provides settingsRequests,
    ) {
        TelvyRoot(deviceType = deviceType) {
            val entry by navController.currentBackStackEntryAsState()
            val destination = entry?.destination
            val accounts = rememberAccountSwitcherUi(accountSwitcher, navController, settingsRequests)
            val topLevel by navController.currentTopLevelDestinationAsState()
            PlayerWindowEffect(playerVisible = destination?.hasRoute<PlayerRoute>() == true, deviceType = deviceType)
            VoiceSearchNavigation(navController)
            val content: @Composable () -> Unit = {
                // Outermost key observer: sees every Back key press first (BackPressTracker). Then the modal guard:
                // while a dialog or sheet is shown, no key acts outside it (remote-control §3.8).
                Box(
                    Modifier.fillMaxSize()
                        .onPreviewKeyEvent(backPress::onKeyEvent)
                        .onPreviewKeyEvent(modals::guardKey),
                ) {
                    FallbackFocus(destination, deviceType, contentFocus) {
                        AppChrome(modifier, deviceType, navController, contentFocus, navHost, accounts)
                        accounts?.let {
                            AccountSwitcherLayers(it, chromeShown = destination == null || topLevel != null)
                        }
                        // Inside FallbackFocus: a focused remote prompt counts as app focus (no fallback steal).
                        overlay()
                    }
                }
            }
            RootKeys(navController, deviceType, content)
            // After the NavHost: a platform Back goes to a shown modal first, then to the screen's own Back step, and
            // only then to the NavHost.
            PlatformBackHandler(modals, screenBack, backPress)
        }
    }
}

/**
 * Keeps keys flowing when a destination change removes the focused node (e.g. hiding the chrome on a detail route)
 * and the new destination focuses nothing: the app root takes focus, so Back/`Esc` reach their handlers, and a D-pad
 * key while the root itself is focused enters the content ([content] requester, in the key's direction). Not used on
 * phones (touch first).
 *
 * The root is focusable only while it takes focus here (navigation-restyle §3.7): an unconsumed Back at the start
 * destination, which Compose on Android turns into `moveFocus(Exit)`, must not park focus on it, but reach the platform
 * (app-shells §7 decision 5).
 */
@Composable
private fun FallbackFocus(
    destination: NavDestination?,
    deviceType: DeviceType,
    contentFocus: ContentFocus,
    content: @Composable () -> Unit,
) {
    val requester = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    val root = remember(deviceType) { RootFocus(leftToNavigation = deviceType == DeviceType.Tv) }
    val modals = LocalModalOpen.current
    if (deviceType != DeviceType.Phone) {
        LaunchedEffect(destination, hasFocus) {
            if (destination == null || hasFocus) return@LaunchedEffect
            // Give the destination's own initial focus a chance first.
            repeat(FallbackFocusFrames) { withFrameNanos { } }
            // A shown dialog or sheet takes the focus (screens-restyle §3.1): never the root below it.
            if (!hasFocus && !modals.focusTop()) root.take(requester)
        }
    }
    val focusManager = LocalFocusManager.current
    Box(
        Modifier.fillMaxSize()
            .focusRequester(requester)
            .onFocusChanged {
                hasFocus = it.hasFocus
                contentFocus.appHasFocus = it.hasFocus
                root.onFocusChanged(it.isFocused)
            }
            .onKeyEvent { event -> root.onKeyEvent(event, contentFocus, focusManager) }
            .focusProperties { canFocus = root.focusable }
            .focusTarget(),
    ) {
        content()
    }
}

/** UI-thread state of [FallbackFocus]'s root focus target; plain fields, read by focus searches only. */
internal class RootFocus(private val leftToNavigation: Boolean = false) {
    /** True only while the root takes focus or holds it itself. */
    var focusable = false
        private set
    private var focused = false

    fun take(requester: FocusRequester) {
        focusable = true
        if (!requester.requestFocus()) focusable = false
    }

    fun onFocusChanged(isFocused: Boolean) {
        focused = isFocused
        if (!isFocused) focusable = false
    }

    /**
     * While the root itself is focused, a D-pad KeyDown can find no target (a focus search from a focused node only
     * looks at its siblings), so it enters the content in the key's direction, else any focusable child. On TV
     * ([leftToNavigation]) Left goes to the drawer first, as from any element at the content's start edge (its
     * `onEnter` picks the selected item, navigation-restyle §3.8 / AC-16), and only then into the content.
     */
    fun onKeyEvent(event: KeyEvent, content: ContentFocus, focusManager: FocusManager): Boolean {
        val direction = DpadDirection.fromKey(event.key)
        if (!focused || direction == null || event.type != KeyEventType.KeyDown) return false
        val focusDirection = direction.toFocusDirection()
        val toNavigation = leftToNavigation && direction == DpadDirection.Left
        return (toNavigation && content.navigation.tryFocus(focusDirection)) ||
            content.requester.tryFocus(focusDirection) ||
            focusManager.moveFocus(FocusDirection.Enter)
    }

    private fun FocusRequester.tryFocus(direction: FocusDirection): Boolean =
        runCatching { requestFocus(direction) }
            .onFailure { e -> Log.d(TAG) { "Safety net: requestFocus($direction) failed: ${e::class.simpleName}" } }
            .getOrDefault(false)

    private companion object {
        const val TAG = "RootFocus"
    }
}

internal const val FallbackFocusFrames = 2

internal val DesktopBackKeys = setOf(Key.Escape, Key.Back)
internal val RemoteBackKeys = setOf(Key.Back)

internal fun NavGraphBuilder.appDestinations(navController: NavController) {
    composable<HomeRoute> {
        val directToPlayer = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
        HomeScreen(
            viewModel = koinViewModel<HomeViewModel>(),
            onOpenVideo = { navController.openVideoCard(it, directToPlayer) },
            onOpenChannel = { navController.openChannel(it) },
            onOpenPlaylist = { navController.openPlaylist(it) },
            onSignIn = { navController.navigate(SignInRoute) { launchSingleTop = true } },
            videoMenuActions = senderMenuActions(navController),
        )
    }
    composable<SearchRoute> {
        val directToPlayer = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
        SearchScreen(
            viewModel = koinViewModel<SearchViewModel>(),
            onOpenVideo = { navController.openVideoCard(it, directToPlayer) },
            onOpenChannel = { navController.openChannel(it) },
            onOpenPlaylist = { navController.openPlaylist(it) },
            videoMenuActions = senderMenuActions(navController),
        )
    }
    composable<LibraryRoute> {
        val directToPlayer = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
        // library §3.8: PlaybackHistory (and with it the account purge) is resolved on the first Library
        // composition, off the main thread, never at app start.
        val historyLoader = koinInject<PlaybackHistoryLoader>()
        LaunchedEffect(historyLoader) { historyLoader.start() }
        LibraryScreen(
            viewModel = koinViewModel<LibraryViewModel>(),
            onOpenVideo = { navController.openVideoCard(it, directToPlayer) },
            onOpenChannel = { navController.openChannel(it) },
            onOpenPlaylist = { navController.openPlaylist(it) },
            onSignIn = { navController.navigate(SignInRoute) { launchSingleTop = true } },
            videoMenuActions = senderMenuActions(navController),
        )
    }
    settingsDestinations(navController)
    remoteSenderDestinations(navController)
    channelAndPlaylistDestinations(navController)
    // No deep link (§7 decision 4): only reachable by in-app navigation.
    composable<SignInRoute> {
        SignInScreen(
            viewModel = koinViewModel<SignInViewModel>(),
            onSignedIn = { navController.popBackStack() },
            onClose = { navController.popBackStack() },
        )
    }
    composable<UpdateRoute> {
        UpdateScreen(viewModel = koinViewModel<UpdateViewModel>(), onClose = { navController.popBackStack() })
    }
    videoDestinations(navController)
}

/** features-public PR-C: video details and the player (§3.1, §3.10). */
private fun NavGraphBuilder.videoDestinations(navController: NavController) {
    composable<VideoRoute> { entry ->
        val isTv = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
        ValidArgument(entry.toRoute<VideoRoute>().videoIdOrNull()) { id ->
            VideoScreen(
                viewModel = koinViewModel<VideoViewModel> { parametersOf(id) },
                onPlay = { videoId, start ->
                    navController.openPlayer(PlayerRoute(videoId.value, startPositionMs = start.inWholeMilliseconds))
                },
                onOpenVideo = { navController.openVideoCard(it, directToPlayer = isTv) },
                onOpenChannel = { navController.openChannel(it) },
                onOpenPlaylist = { navController.openPlaylist(it) },
                onPlayOnTv = senderPlayVideo(LocalSenderUi.current, navController),
            )
        }
    }
    composable<PlayerRoute> { entry ->
        val route = entry.toRoute<PlayerRoute>()
        ValidArgument(route.videoIdOrNull()) { id -> PlayerDestination(navController, route, id) }
    }
}

/**
 * Video card selection (features-public §3.1, §7 decision 1): TV opens the player directly, Phone/Desktop the
 * details. A no-op while the target route is not registered yet (AC-23: PR-C adds `VideoRoute`/`PlayerRoute`).
 */
internal fun NavController.openVideoCard(id: VideoId, directToPlayer: Boolean) {
    val registered = if (directToPlayer) graph.findNode<PlayerRoute>() else graph.findNode<VideoRoute>()
    if (registered != null) openVideo(id.value, directToPlayer)
}

/** Channel callbacks of every screen (search, video, player, playlist) open [ChannelRoute] (AC-48). */
internal fun NavController.openChannel(id: ChannelId) {
    navigate(ChannelRoute(id.value))
}

/** Playlist callbacks of every screen (search, video, channel) open [PlaylistRoute] (AC-48). */
internal fun NavController.openPlaylist(id: PlaylistId) {
    navigate(PlaylistRoute(id.value))
}

/** Non-modal update banner above the NavHost; hidden on the update screen itself, never takes focus. */
@Composable
internal fun AppUpdateBanner(navController: NavController) {
    val entry by navController.currentBackStackEntryAsState()
    if (entry?.destination?.hasRoute<UpdateRoute>() == true) return
    UpdateBanner(
        viewModel = koinViewModel<UpdateViewModel>(),
        onOpen = { navController.navigate(UpdateRoute) { launchSingleTop = true } },
    )
}

/**
 * Key back: a key in [backKeys] (`Esc` on Desktop, the remote/system `Back` key everywhere) that no focused child
 * consumed pops the back stack unless only the start destination is left. While a text field in [content] has an
 * active text input session it keeps `Esc` (Compose text fields do not consume it themselves); `Back` is left to the
 * IME, which consumes it while shown. `Backspace` is deliberately not a back key.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun EscapeToBack(
    navController: NavController,
    backKeys: Set<Key> = DesktopBackKeys,
    content: @Composable () -> Unit,
) {
    val textInput = remember { TextInputTracker() }
    // Keys whose KeyDown this handler took; the pop happens on the matching KeyUp, so auto-repeated KeyDowns of a
    // held remote Back key pop one screen, not several.
    val pressed = remember { mutableSetOf<Key>() }
    val modals = LocalModalOpen.current
    Box(
        Modifier.onKeyEvent { event ->
            val keptByTextField = event.key == Key.Escape && textInput.isActive
            // screens-restyle AC-3a: a shown dialog or sheet owns every key (defence in depth; it consumes them).
            val ignored = event.key !in backKeys || keptByTextField || modals.isOpen
            if (ignored || navController.previousBackStackEntry == null) {
                pressed -= event.key
                return@onKeyEvent false
            }
            when (event.type) {
                KeyEventType.KeyDown -> pressed += event.key
                KeyEventType.KeyUp -> if (pressed.remove(event.key)) navController.popBackStack()
            }
            true
        },
    ) {
        InterceptPlatformTextInput(textInput, content)
    }
}

/** Counts text input sessions started by text fields below it (one is active while a text field is focused). */
@OptIn(ExperimentalComposeUiApi::class)
private class TextInputTracker : PlatformTextInputInterceptor {
    private var sessions by mutableIntStateOf(0)

    val isActive: Boolean get() = sessions > 0

    override suspend fun interceptStartInputMethod(
        request: PlatformTextInputMethodRequest,
        nextHandler: PlatformTextInputSession,
    ): Nothing {
        sessions++
        try {
            nextHandler.startInputMethod(request)
        } finally {
            sessions--
        }
    }
}
