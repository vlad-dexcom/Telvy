package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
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
import tv.telvy.core.designsystem.adaptive.AdaptiveScaffold
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.rememberDeviceType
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
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.UpdateRoute
import tv.telvy.core.navigation.VideoRoute
import tv.telvy.core.navigation.currentTopLevelDestinationAsState
import tv.telvy.core.navigation.isFullWindow
import tv.telvy.core.navigation.navigateToTopLevel
import tv.telvy.core.navigation.openPlayer
import tv.telvy.core.navigation.openVideo
import tv.telvy.core.navigation.videoIdOrNull
import tv.telvy.core.ui.LocalVideoBranding
import tv.telvy.core.ui.ValidArgument
import tv.telvy.core.ui.VideoBrandingProvider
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
    LaunchedEffect(updates) { updates.checkAutomatically() }
    // Coil singleton (features-public §3.10): YouTube-host allow-list on a dedicated plain client. Resolved lazily
    // on the first image request (no Koin lookup while composing).
    setSingletonImageLoaderFactory { KoinPlatform.getKoin().get<ImageLoader>() }
    // third-party §3.6.3: DeArrow branding for cards, the video header and the player overlay. Resolving it creates
    // no HttpClient (the DeArrow client is built on its first request).
    CompositionLocalProvider(LocalVideoBranding provides koinInject<VideoBrandingProvider>()) {
        TelvyAppContent(
            modifier,
            deviceType,
            navController,
            // remote-control §3.9: the pairing prompt and connection notice above the NavHost (receivers only).
            overlay = { RemoteOverlays(navController) },
        ) { appDestinations(navController) }
    }
    ExternalRequestsEffect(navController)
}

/** [TelvyApp] with the [destinations] of its NavHost as a parameter (tests use stateful destinations). */
@Suppress("LongMethod") // The app shell's wiring in one place: chrome, NavHost, focus fallbacks and back keys.
@Composable
internal fun TelvyAppContent(
    modifier: Modifier,
    deviceType: DeviceType,
    navController: NavHostController,
    overlay: @Composable () -> Unit = {},
    destinations: NavGraphBuilder.() -> Unit,
) {
    // Movable: a layout switch (e.g. phone rotation across 600dp moves between AdaptiveScaffold's Column and Row)
    // must move the NavHost, not recreate it, or every rememberSaveable in its destinations would be lost.
    // Updated synchronously by focus events (no snapshot): the side menu's start focus reads it in the same frame.
    val contentFocus = remember { ContentFocus() }
    val navHost = remember(navController) {
        movableContentOf { padding: PaddingValues ->
            // tv-home-hero §3.5: Home pads its own foreground, so its backdrop reaches under the TV overscan.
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
    TelvyRoot(deviceType = deviceType) {
        val selected by navController.currentTopLevelDestinationAsState()
        val entry by navController.currentBackStackEntryAsState()
        val destination = entry?.destination
        // features-public §3.1: chrome only on top-level destinations (and before the first entry exists).
        val showChrome = destination == null || selected != null
        val fullWindow = destination.isFullWindow()
        PlayerWindowEffect(playerVisible = destination?.hasRoute<PlayerRoute>() == true, deviceType = deviceType)
        VoiceSearchNavigation(navController)
        // Initial focus on the selected item only once: returning from a detail route must not steal focus from
        // the destination, whose rows restore their own focus.
        var focusNavigationOnStart by rememberSaveable { mutableStateOf(deviceType != DeviceType.Phone) }
        LaunchedEffect(showChrome) { if (!showChrome) focusNavigationOnStart = false }
        val scaffold: @Composable () -> Unit = {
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
                        )
                    },
                    // Edge-to-edge on Android: keep the navigation and content clear of system bars/cutouts.
                    modifier = modifier.fillMaxSize().safeDrawingPadding(),
                    content = navHost,
                )
                // Video runs edge to edge: no insets and no TV overscan padding.
                fullWindow -> Box(modifier.fillMaxSize()) { navHost(PaddingValues(0.dp)) }
                else -> Box(modifier.fillMaxSize().safeDrawingPadding()) {
                    navHost(LocalAdaptiveInfo.current.contentPadding)
                }
            }
            overlay() // Inside FallbackFocus: a focused remote prompt counts as app focus (no fallback steal).
        }
        val content: @Composable () -> Unit = { FallbackFocus(destination, deviceType, scaffold) }
        // Back keys no focused child consumed pop the back stack. Without this, Compose on Android uses an unconsumed
        // remote Back to move focus out of nested focus groups first, so leaving a detail screen took several presses.
        val backKeys = if (deviceType == DeviceType.Desktop) DesktopBackKeys else RemoteBackKeys
        // voice-search §3.4: remote search/voice keys; normal Desktop keyboards have none, so nothing is mapped there.
        if (deviceType == DeviceType.Desktop) {
            EscapeToBack(navController, backKeys, content)
        } else {
            SearchKeysToVoice(navController) { EscapeToBack(navController, backKeys, content) }
        }
    }
}

/**
 * Keeps keys flowing when a destination change removes the focused node (e.g. hiding the chrome on a detail route)
 * and the new destination focuses nothing: the app root takes focus, so Back/`Esc` reach their handlers and the
 * first D-pad key enters the content. Not used on phones (touch first).
 */
@Composable
private fun FallbackFocus(destination: NavDestination?, deviceType: DeviceType, content: @Composable () -> Unit) {
    val requester = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    if (deviceType != DeviceType.Phone) {
        LaunchedEffect(destination, hasFocus) {
            if (destination == null || hasFocus) return@LaunchedEffect
            // Give the destination's own initial focus a chance first.
            repeat(FallbackFocusFrames) { withFrameNanos { } }
            if (!hasFocus) requester.requestFocus()
        }
    }
    Box(Modifier.fillMaxSize().focusRequester(requester).onFocusChanged { hasFocus = it.hasFocus }.focusTarget()) {
        content()
    }
}

private const val FallbackFocusFrames = 2

/**
 * Whether the NavHost content holds focus; plain field, read by [TopLevelNavigation]'s start focus. [requester] is
 * the target of Right from the vertical navigation (navigation-restyle §3.5).
 */
private class ContentFocus {
    var hasFocus = false
    val requester = FocusRequester()
}

private val DesktopBackKeys = setOf(Key.Escape, Key.Back)
private val RemoteBackKeys = setOf(Key.Back)

internal fun NavGraphBuilder.appDestinations(navController: NavController) {
    composable<HomeRoute> {
        val directToPlayer = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
        HomeScreen(
            viewModel = koinViewModel<HomeViewModel>(),
            onOpenVideo = { navController.openVideoCard(it, directToPlayer) },
            onOpenChannel = { navController.openChannel(it) },
            onOpenPlaylist = { navController.openPlaylist(it) },
            onSignIn = { navController.navigate(SignInRoute) { launchSingleTop = true } },
            // tv-home-hero §3.5: Play opens the player, Details the video details, on every device type.
            onPlay = { navController.openVideoCard(it, directToPlayer = true) },
            onOpenDetails = { navController.openVideoCard(it, directToPlayer = false) },
            contentPadding = LocalHomeContentPadding.current,
            backdropFollowsFocus = rememberBackdropFollowsFocus(),
        )
    }
    composable<SearchRoute> {
        val directToPlayer = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
        SearchScreen(
            viewModel = koinViewModel<SearchViewModel>(),
            onOpenVideo = { navController.openVideoCard(it, directToPlayer) },
            onOpenChannel = { navController.openChannel(it) },
            onOpenPlaylist = { navController.openPlaylist(it) },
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
        )
    }
    settingsDestinations(navController)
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
private fun AppUpdateBanner(navController: NavController) {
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
    Box(
        Modifier.onKeyEvent { event ->
            val keptByTextField = event.key == Key.Escape && textInput.isActive
            if (event.key !in backKeys || keptByTextField || navController.previousBackStackEntry == null) {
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
