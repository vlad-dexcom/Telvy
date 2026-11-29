package tv.telvy.core.navigation

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.navigation.compose.navigation
import androidx.navigation.toRoute
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalTestApi::class)
class TopLevelRoutesTest : NavigationUiTest() {
    /** AC-1: entries are Home, Search, Library, Settings in that order and Start is Home. */
    @Test
    fun ac1EntriesOrderAndStart() {
        assertEquals(
            listOf("Home", "Search", "Library", "Settings"),
            TopLevelDestination.entries.map { it.name },
        )
        assertEquals(
            listOf(HomeRoute, SearchRoute, LibraryRoute, SettingsRoute),
            TopLevelDestination.entries.map { it.route },
        )
        assertEquals(TopLevelDestination.Home, TopLevelDestination.Start)
    }

    /** AC-1: every route round-trips through type-safe navigation in a NavHost. */
    @Test
    fun ac1RoutesRoundTripThroughNavHost() = runComposeUiTest {
        flatGraph()
        for (destination in TopLevelDestination.entries) {
            select(destination)
            onNodeWithTag("title").assertTextEquals(destination.name)
            val decoded: TopLevelRoute = runOnIdle {
                val entry = nav.currentBackStackEntry!!
                when (destination) {
                    TopLevelDestination.Home -> entry.toRoute<HomeRoute>()
                    TopLevelDestination.Search -> entry.toRoute<SearchRoute>()
                    TopLevelDestination.Library -> entry.toRoute<LibraryRoute>()
                    TopLevelDestination.Settings -> entry.toRoute<SettingsRoute>()
                }
            }
            assertEquals(destination.route, decoded)
        }
    }

    /** AC-2: Home → Search, Back → Home; switching never stacks more than Home + one other entry. */
    @Test
    fun ac2BackFromTopLevelReturnsToHome() = runComposeUiTest {
        flatGraph()
        select(TopLevelDestination.Search)
        onNodeWithTag("title").assertTextEquals("Search")
        assertEquals(listOf(TopLevelDestination.Home, TopLevelDestination.Search), visibleStack())
        runOnIdle { nav.popBackStack() }
        onNodeWithTag("title").assertTextEquals("Home")
        assertNull(runOnIdle { nav.previousBackStackEntry })

        select(TopLevelDestination.Search)
        select(TopLevelDestination.Library)
        select(TopLevelDestination.Settings)
        assertEquals(listOf(TopLevelDestination.Home, TopLevelDestination.Settings), visibleStack())
        runOnIdle { nav.popBackStack() }
        assertEquals(TopLevelDestination.Home, current())
        assertNull(runOnIdle { nav.previousBackStackEntry })
    }
}
