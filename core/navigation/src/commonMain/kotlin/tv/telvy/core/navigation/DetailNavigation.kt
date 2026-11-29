package tv.telvy.core.navigation

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.toRoute

/** True for destinations drawn without top-level navigation chrome (currently [PlayerRoute]). */
public fun NavDestination?.isFullWindow(): Boolean = this?.hasRoute<PlayerRoute>() == true

/** Autoplay/"next": navigates to [route], replacing the current [PlayerRoute] entry (the back stack does not grow). */
public fun NavController.replacePlayer(route: PlayerRoute) {
    if (currentBackStackEntry?.isPlayer() != true) {
        openPlayer(route)
        return
    }
    // The current entry is the only PlayerRoute on the stack (openPlayer keeps at most one).
    navigate(route) {
        popUpTo<PlayerRoute> { inclusive = true }
    }
}

/**
 * Video card selection (features-public §7 decision 1). [directToPlayer] = true (TV): opens `PlayerRoute(videoId)`
 * via [openPlayer]; false (Phone/Desktop): navigates to `VideoRoute(videoId)`.
 */
public fun NavController.openVideo(videoId: String, directToPlayer: Boolean) {
    if (directToPlayer) openPlayer(PlayerRoute(videoId)) else navigate(VideoRoute(videoId))
}

/**
 * Opens [route] keeping at most one [PlayerRoute] on the back stack. If the PlayerRoute directly below the current
 * entry has the same videoId and `route.startPositionMs == 0`, pops back to it (playback resumes where it was).
 * Otherwise any PlayerRoute on the stack is popped (inclusive) and [route] is pushed.
 */
public fun NavController.openPlayer(route: PlayerRoute) {
    if (route.startPositionMs == 0L && previousBackStackEntry.isPlayerOf(route.videoId)) {
        popBackStack()
        return
    }
    navigate(route) {
        // Ignored by navigation when no PlayerRoute is on the stack.
        popUpTo<PlayerRoute> { inclusive = true }
    }
}

private fun NavBackStackEntry.isPlayer(): Boolean = destination.hasRoute<PlayerRoute>()

private fun NavBackStackEntry?.isPlayerOf(videoId: String): Boolean =
    this != null && isPlayer() && toRoute<PlayerRoute>().videoId == videoId
