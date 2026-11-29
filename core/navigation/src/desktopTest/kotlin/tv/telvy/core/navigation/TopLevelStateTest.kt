package tv.telvy.core.navigation

import androidx.compose.runtime.getValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class TopLevelStateTest : NavigationUiTest() {
    /** AC-3: Search → Library → Search restores Search's rememberSaveable state. */
    @Test
    fun ac3SwitchingRestoresSavedState() = runComposeUiTest {
        flatGraph()
        select(TopLevelDestination.Search)
        repeat(2) { onNodeWithTag("increment").performClick() }
        onNodeWithTag("count").assertTextEquals("2")
        select(TopLevelDestination.Library)
        onNodeWithTag("count").assertTextEquals("0")
        select(TopLevelDestination.Search)
        onNodeWithTag("title").assertTextEquals("Search")
        onNodeWithTag("count").assertTextEquals("2")
    }

    /** AC-3: re-selecting the current destination does not add a duplicate entry (launchSingleTop). */
    @Test
    fun ac3ReselectingDoesNotDuplicate() = runComposeUiTest {
        flatGraph()
        select(TopLevelDestination.Search)
        onNodeWithTag("increment").performClick()
        select(TopLevelDestination.Search)
        select(TopLevelDestination.Search)
        onNodeWithTag("count").assertTextEquals("1")
        assertEquals(listOf(TopLevelDestination.Home, TopLevelDestination.Search), visibleStack())
        runOnIdle { nav.popBackStack() }
        assertEquals(TopLevelDestination.Home, current())
    }

    /** AC-3: re-selecting the current destination pops its nested stack to its root. */
    @Test
    fun ac3ReselectingPopsToRoot() = runComposeUiTest {
        nestedGraph()
        select(TopLevelDestination.Search)
        runOnIdle { nav.navigate(SearchResults("cats")) }
        onNodeWithTag("results").assertExists()
        assertEquals(TopLevelDestination.Search, current())
        select(TopLevelDestination.Search)
        onNodeWithTag("results").assertDoesNotExist()
        onNodeWithTag("title").assertTextEquals("Search")
        assertTrue(runOnIdle { nav.currentDestination!!.hasRoute(SearchRoot::class) })
    }

    /** AC-4: topLevelDestination() maps top-level and nested destinations and returns null for null. */
    @Test
    fun ac4TopLevelDestinationMapping() = runComposeUiTest {
        nestedGraph()
        assertEquals(TopLevelDestination.Home, current())
        for (destination in TopLevelDestination.entries) {
            select(destination)
            assertEquals(destination, current())
        }
        select(TopLevelDestination.Search)
        runOnIdle { nav.navigate(SearchResults("dogs")) }
        assertEquals(TopLevelDestination.Search, current())
        val nested = runOnIdle { nav.currentDestination!! }
        assertTrue(nested.hasRoute(SearchResults::class))
        assertEquals(TopLevelDestination.Search, nested.topLevelDestination())
        assertNull(null.topLevelDestination())
        val root = runOnIdle { nav.graph }
        assertNull(root.topLevelDestination())
        assertFalse(root.hasRoute(SearchRoute::class))
    }

    /** AC-4: the composable state follows the current back stack entry. */
    @Test
    fun ac4CurrentTopLevelDestinationAsState() = runComposeUiTest {
        var observed: TopLevelDestination? = null
        setContent {
            nav = rememberNavController()
            val current by nav.currentTopLevelDestinationAsState()
            observed = current
            NavHost(nav, startDestination = HomeRoute) {
                composable<HomeRoute> { CounterScreen(TopLevelDestination.Home) }
                composable<SearchRoute> { CounterScreen(TopLevelDestination.Search) }
                composable<LibraryRoute> { CounterScreen(TopLevelDestination.Library) }
                composable<SettingsRoute> { CounterScreen(TopLevelDestination.Settings) }
            }
        }
        waitForIdle()
        assertEquals(TopLevelDestination.Home, observed)
        select(TopLevelDestination.Library)
        assertEquals(TopLevelDestination.Library, observed)
    }
}
