package tv.telvy.app

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.ChannelRoute
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.PlaylistRoute
import tv.telvy.core.navigation.channelIdOrNull
import tv.telvy.core.navigation.openPlayer
import tv.telvy.core.navigation.playlistIdOrNull
import tv.telvy.core.ui.ValidArgument
import tv.telvy.feature.channel.ChannelScreen
import tv.telvy.feature.channel.ChannelViewModel
import tv.telvy.feature.playlist.PlaylistScreen
import tv.telvy.feature.playlist.PlaylistViewModel

/**
 * features-public PR-D (§3.1, AC-48): [ChannelRoute] and [PlaylistRoute]. Route arguments are validated before any
 * ViewModel exists (AC-6); a channel card opens the player directly on TV ([openVideoCard], §7 decision 1), and a
 * playlist plays in playlist context ([openPlayer] with `playlistId`).
 */
internal fun NavGraphBuilder.channelAndPlaylistDestinations(navController: NavController) {
    composable<ChannelRoute> { entry ->
        ValidArgument(entry.toRoute<ChannelRoute>().channelIdOrNull()) { id ->
            val directToPlayer = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
            ChannelScreen(
                viewModel = koinViewModel<ChannelViewModel> { parametersOf(id) },
                onOpenVideo = { navController.openVideoCard(it, directToPlayer) },
                onOpenPlaylist = navController::openPlaylist,
            )
        }
    }
    composable<PlaylistRoute> { entry ->
        ValidArgument(entry.toRoute<PlaylistRoute>().playlistIdOrNull()) { id ->
            PlaylistScreen(
                viewModel = koinViewModel<PlaylistViewModel> { parametersOf(id) },
                onPlay = navController::playInPlaylist,
                onOpenChannel = navController::openChannel,
                videoMenuActions = senderMenuActions(navController),
            )
        }
    }
}

/** Play all / playlist item: the player in playlist context (§3.8). */
internal fun NavController.playInPlaylist(video: VideoId, playlist: PlaylistId) {
    openPlayer(PlayerRoute(video.value, playlistId = playlist.value))
}
