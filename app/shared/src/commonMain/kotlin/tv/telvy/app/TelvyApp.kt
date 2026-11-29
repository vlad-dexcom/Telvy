package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import org.koin.compose.viewmodel.koinViewModel
import tv.telvy.core.designsystem.adaptive.AdaptiveScaffold
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.rememberDeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.LibraryRoute
import tv.telvy.core.navigation.SearchRoute
import tv.telvy.core.navigation.SettingsRoute
import tv.telvy.core.navigation.SignInRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.UpdateRoute
import tv.telvy.core.navigation.currentTopLevelDestinationAsState
import tv.telvy.core.navigation.navigateToTopLevel
import tv.telvy.feature.auth.SignInScreen
import tv.telvy.feature.auth.SignInViewModel
import tv.telvy.feature.update.UpdateBanner
import tv.telvy.feature.update.UpdateScreen
import tv.telvy.feature.update.UpdateViewModel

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
    TelvyAppContent(modifier, deviceType, navController) { appDestinations(navController) }
}

/** [TelvyApp] with the [destinations] of its NavHost as a parameter (tests use stateful destinations). */
@Composable
internal fun TelvyAppContent(
    modifier: Modifier,
    deviceType: DeviceType,
    navController: NavHostController,
    destinations: NavGraphBuilder.() -> Unit,
) {
    // Movable: a layout switch (e.g. phone rotation across 600dp moves between AdaptiveScaffold's Column and Row)
    // must move the NavHost, not recreate it, or every rememberSaveable in its destinations would be lost.
    val navHost = remember(navController) {
        movableContentOf { padding: PaddingValues ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                AppUpdateBanner(navController)
                NavHost(
                    navController = navController,
                    startDestination = TopLevelDestination.Start.route,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    builder = destinations,
                )
            }
        }
    }
    TelvyRoot(deviceType = deviceType) {
        val selected by navController.currentTopLevelDestinationAsState()
        val scaffold: @Composable () -> Unit = {
            AdaptiveScaffold(
                navigation = { layout ->
                    TopLevelNavigation(
                        layout = layout,
                        selected = selected,
                        onSelect = navController::navigateToTopLevel,
                        focusSelectedOnStart = deviceType != DeviceType.Phone,
                    )
                },
                // Edge-to-edge on Android: keep the navigation and content clear of system bars/cutouts.
                modifier = modifier.fillMaxSize().safeDrawingPadding(),
                content = navHost,
            )
        }
        if (deviceType == DeviceType.Desktop) EscapeToBack(navController, scaffold) else scaffold()
    }
}

internal fun NavGraphBuilder.appDestinations(navController: NavController) {
    composable<HomeRoute> { PlaceholderScreen(TopLevelDestination.Home) }
    composable<SearchRoute> { PlaceholderScreen(TopLevelDestination.Search) }
    composable<LibraryRoute> { PlaceholderScreen(TopLevelDestination.Library) }
    composable<SettingsRoute> { PlaceholderScreen(TopLevelDestination.Settings) }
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
 * Desktop back: an `Esc` that no focused child consumed pops the back stack unless only the start destination is
 * left. While a text field in [content] has an active text input session it keeps `Esc` (Compose text fields do not
 * consume it themselves). `Backspace` is deliberately not a back key.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun EscapeToBack(navController: NavController, content: @Composable () -> Unit) {
    val textInput = remember { TextInputTracker() }
    Box(
        Modifier.onKeyEvent { event ->
            if (event.key != Key.Escape || textInput.isActive || navController.previousBackStackEntry == null) {
                return@onKeyEvent false
            }
            if (event.type == KeyEventType.KeyDown) navController.popBackStack()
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
