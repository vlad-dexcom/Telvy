package tv.telvy.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.navigation.NavController
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyLoading
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.VideoRoute
import tv.telvy.core.navigation.playlistIdOrNull
import tv.telvy.core.navigation.replacePlayer
import tv.telvy.core.navigation.startPosition
import tv.telvy.feature.player.PlayerArgs
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.feature.player.PlayerScreen
import tv.telvy.feature.player.PlayerViewModel

internal const val PlayerEngineLoadingTag = "player_engine_loading"

/**
 * The `PlayerRoute` destination (features-public §3.1, §3.10). The engine comes from the [PlayerEngineLoader]: Desktop
 * creates it (libmpv) off the main thread, and until then the route only shows loading.
 */
@Composable
internal fun PlayerDestination(navController: NavController, route: PlayerRoute, id: VideoId) {
    val loader = koinInject<PlayerEngineLoader>()
    val engine by remember(loader) { loader.start() }.collectAsState()
    // library §3.8: PlaybackHistory is created off the main thread before the ViewModel binding resolves it.
    val historyLoader = koinInject<PlaybackHistoryLoader>()
    val history by remember(historyLoader) { historyLoader.start() }.collectAsState()
    val loaded = engine
    if (loaded == null || history == null) {
        TelvyLoading(Modifier.fillMaxSize().background(Color.Black).testTag(PlayerEngineLoadingTag))
    } else {
        PlayerWithEngine(navController, route, id, loaded)
    }
}

@Composable
private fun PlayerWithEngine(navController: NavController, route: PlayerRoute, id: VideoId, engine: PlayerEngine) {
    val isTv = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
    // Scoped to this PlayerRoute entry: survives configuration changes and VideoRoute pushed above it (TV).
    val viewModel = koinViewModel<PlayerViewModel> {
        parametersOf(PlayerArgs(id, route.playlistIdOrNull(), route.startPosition, route.remoteQueue))
    }
    PlayerScreen(
        viewModel = viewModel,
        surfaceRenderer = engine.surfaceRenderer,
        onNavigate = navController::replacePlayer,
        onOpenChannel = { navController.openChannel(it) },
        onBack = { navController.popBackStack() },
        onOpenDetails = if (isTv) {
            { videoId -> navController.navigate(VideoRoute(videoId.value)) }
        } else {
            null
        },
        pictureInPicture = engine.pictureInPicture,
        fullscreen = engine.fullscreen,
        // remote-sender §3.8: the phone's cast button (null on TV and Desktop).
        castButton = senderCastButton(LocalSenderUi.current, navController, pause = viewModel::pause),
    )
}
