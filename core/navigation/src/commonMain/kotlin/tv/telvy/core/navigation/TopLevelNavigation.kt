package tv.telvy.core.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.currentBackStackEntryAsState

/**
 * Switches to a top-level destination: pops up to the start destination saving state, launchSingleTop,
 * restoreState. Re-selecting the current destination pops its stack to its root.
 */
public fun NavController.navigateToTopLevel(destination: TopLevelDestination) {
    if (currentDestination.topLevelDestination() == destination) {
        val node = graph.findNode(destination.route)
        val root = if (node is NavGraph) node.findStartDestination() else node
        root?.route?.let { popBackStack(it, inclusive = false) }
    } else {
        navigate(destination.route) {
            graph.findStartDestination().route?.let { popUpTo(it) { saveState = true } }
            launchSingleTop = true
            restoreState = true
        }
    }
}

/** Top-level destination that [this] destination belongs to (via NavDestination.hierarchy + hasRoute), or null. */
public fun NavDestination?.topLevelDestination(): TopLevelDestination? {
    if (this == null) return null
    // Innermost first: a destination nested in another top-level graph maps to its closest top-level ancestor.
    return hierarchy.firstNotNullOfOrNull { node ->
        TopLevelDestination.entries.firstOrNull { node.hasRoute(it.route::class) }
    }
}

/** Observes the current back stack entry and maps it with [topLevelDestination]. */
@Composable
public fun NavController.currentTopLevelDestinationAsState(): State<TopLevelDestination?> {
    val entry = currentBackStackEntryAsState()
    return remember(entry) { derivedStateOf { entry.value?.destination.topLevelDestination() } }
}
