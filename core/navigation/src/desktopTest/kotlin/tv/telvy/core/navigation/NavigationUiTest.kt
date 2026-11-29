package tv.telvy.core.navigation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.navigation
import androidx.navigation.compose.rememberNavController
import kotlinx.serialization.Serializable

@Serializable
internal data object SearchRoot

@Serializable
internal data class SearchResults(val query: String)

/** Test NavHosts over the top-level routes and helpers to drive them. */
@OptIn(ExperimentalTestApi::class)
@Suppress("UnnecessaryAbstractClass") // Base for the navigation UI test classes; never run on its own.
abstract class NavigationUiTest {
    protected lateinit var nav: NavHostController

    /** Flat graph: one composable per top-level route, each with a saveable counter. */
    protected fun ComposeUiTest.flatGraph() = setContent {
        nav = rememberNavController()
        NavHost(nav, startDestination = TopLevelDestination.Start.route) {
            composable<HomeRoute> { CounterScreen(TopLevelDestination.Home) }
            composable<SearchRoute> { CounterScreen(TopLevelDestination.Search) }
            composable<LibraryRoute> { CounterScreen(TopLevelDestination.Library) }
            composable<SettingsRoute> { CounterScreen(TopLevelDestination.Settings) }
        }
    }

    /** Search is a nested graph with its own start destination and a detail destination. */
    protected fun ComposeUiTest.nestedGraph() = setContent {
        nav = rememberNavController()
        NavHost(nav, startDestination = HomeRoute) {
            composable<HomeRoute> { CounterScreen(TopLevelDestination.Home) }
            navigation<SearchRoute>(startDestination = SearchRoot) {
                composable<SearchRoot> { CounterScreen(TopLevelDestination.Search) }
                composable<SearchResults> { BasicText("results", Modifier.testTag("results")) }
            }
            composable<LibraryRoute> { CounterScreen(TopLevelDestination.Library) }
            composable<SettingsRoute> { CounterScreen(TopLevelDestination.Settings) }
        }
    }

    protected fun ComposeUiTest.select(destination: TopLevelDestination) {
        runOnIdle { nav.navigateToTopLevel(destination) }
        waitForIdle()
    }

    protected fun ComposeUiTest.current(): TopLevelDestination? =
        runOnIdle { nav.currentDestination.topLevelDestination() }

    /** Visible (non-graph) back stack, bottom to top, as top-level destinations. */
    protected fun ComposeUiTest.visibleStack(): List<TopLevelDestination?> = runOnIdle {
        val stack = mutableListOf(nav.currentDestination.topLevelDestination())
        val previous = nav.previousBackStackEntry
        // Only the start destination can be below the current top-level entry.
        if (previous != null) stack.add(0, previous.destination.topLevelDestination())
        stack
    }
}

@Composable
internal fun CounterScreen(destination: TopLevelDestination) {
    var count by rememberSaveable { mutableIntStateOf(0) }
    Column {
        BasicText(destination.name, Modifier.testTag("title"))
        BasicText(count.toString(), Modifier.testTag("count"))
        BasicText("+", Modifier.testTag("increment").clickable { count++ })
    }
}
