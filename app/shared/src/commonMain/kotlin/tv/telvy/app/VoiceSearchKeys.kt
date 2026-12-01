package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import org.koin.mp.KoinPlatform
import tv.telvy.core.navigation.SearchRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.navigateToTopLevel
import tv.telvy.core.ui.component.LocalModalOpen
import tv.telvy.feature.search.SearchRequest
import tv.telvy.feature.search.SearchRequests

private val SearchKeys = setOf(Key.Search, Key.VoiceAssist)

/**
 * voice-search §3.4: `Key.Search`/`Key.VoiceAssist` that no focused child consumed open Search and start voice input
 * on key up (from the player route too: it is left like with the Search menu item). Ignored while
 * [LocalModalOpen] reports a shown dialog or sheet.
 */
@Composable
internal fun SearchKeysToVoice(navController: NavController, content: @Composable () -> Unit) {
    val pressed = remember { mutableSetOf<Key>() }
    val modals = LocalModalOpen.current
    Box(
        Modifier.onKeyEvent { event ->
            if (event.key !in SearchKeys) return@onKeyEvent false
            // screens-restyle AC-3a: nothing opens voice search while a dialog or sheet is shown.
            if (modals.isOpen) {
                pressed -= event.key
                return@onKeyEvent false
            }
            when (event.type) {
                KeyEventType.KeyDown -> pressed += event.key
                KeyEventType.KeyUp -> if (pressed.remove(event.key)) requestVoiceSearch(navController)
            }
            true
        },
    ) {
        content()
    }
}

/**
 * Remote key (voice-search §3.4): posts [SearchRequest.StartVoice] (resolved on the key press, never while
 * composing); [VoiceSearchNavigation] then shows Search, whose screen starts voice input. Without the hand-off it only
 * opens Search.
 */
private fun requestVoiceSearch(navController: NavController) {
    val requests = KoinPlatform.getKoinOrNull()?.getOrNull<SearchRequests>()
    if (requests != null) {
        requests.post(SearchRequest.StartVoice)
    } else {
        navController.navigateToTopLevel(TopLevelDestination.Search)
    }
}

/** A pending [SearchRequest.StartVoice] (from the remote key or MainActivity) navigates to Search. */
@Composable
internal fun VoiceSearchNavigation(navController: NavController) {
    LaunchedEffect(navController) {
        val requests = KoinPlatform.getKoinOrNull()?.getOrNull<SearchRequests>() ?: return@LaunchedEffect
        requests.pending.collect { request ->
            val onSearch = navController.currentDestination?.hasRoute<SearchRoute>() == true
            if (request == SearchRequest.StartVoice && !onSearch) {
                navController.navigateToTopLevel(TopLevelDestination.Search)
            }
        }
    }
}
