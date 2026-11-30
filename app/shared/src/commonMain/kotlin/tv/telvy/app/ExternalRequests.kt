package tv.telvy.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavController
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import org.koin.compose.koinInject
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.VideoRoute
import tv.telvy.core.navigation.navigateToTopLevel
import tv.telvy.feature.search.SearchRequest
import tv.telvy.feature.search.SearchRequests

/**
 * voice-search §3.5: requests from Android TV system search, handed over in memory by `ExternalSearchActivity`. A
 * video opens its details ([VideoRoute]) on every device type, never the player; a query shows Search, where
 * SearchScreen consumes and submits it (without writing history).
 */
@Composable
internal fun ExternalRequestsEffect(navController: NavController) {
    val navigation = koinInject<ExternalNavigation>()
    val requests = koinInject<SearchRequests>()
    LaunchedEffect(navigation, navController) {
        navigation.pending.filterNotNull().collect { id ->
            navigation.consume(id)
            navController.openExternalVideo(id)
        }
    }
    LaunchedEffect(requests, navController) {
        requests.pending.filterIsInstance<SearchRequest.ExternalQuery>().collect {
            navController.navigateToTopLevel(TopLevelDestination.Search)
        }
    }
}

/** Details of [id], replacing a player on the back stack (no playback from an external request). */
internal fun NavController.openExternalVideo(id: VideoId) {
    if (graph.findNode<VideoRoute>() == null) return
    navigate(VideoRoute(id.value)) { popUpTo<PlayerRoute> { inclusive = true } }
}
