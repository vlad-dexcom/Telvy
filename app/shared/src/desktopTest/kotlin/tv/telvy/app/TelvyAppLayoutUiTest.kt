package tv.telvy.app

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.NavigationLayout
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.TopLevelDestination
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class TelvyAppLayoutUiTest : TelvyAppUiTest() {
    private val labels = listOf("Home", "Search", "Library", "Settings")

    private fun ComposeUiTest.assertLayout(layout: NavigationLayout) {
        onNodeWithTag(navigationTestTag(layout)).assertExists()
        NavigationLayout.entries.filter { it != layout }.forEach {
            onAllNodesWithTag(navigationTestTag(it)).assertCountEquals(0)
        }
        TopLevelDestination.entries.forEachIndexed { index, destination ->
            item(destination).assertTextEquals(labels[index])
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        }
    }

    /** AC-5: TV → side menu with four localized items. */
    @Test
    fun ac5TvRendersSideMenu() = runComposeUiTest {
        start()
        app(DeviceType.Tv, 960.dp, 540.dp)
        assertLayout(NavigationLayout.SideMenu)
    }

    /** AC-5: compact phone → bottom bar. */
    @Test
    fun ac5CompactPhoneRendersBottomBar() = runComposeUiTest {
        start()
        app(DeviceType.Phone, 360.dp, 640.dp)
        assertLayout(NavigationLayout.BottomBar)
    }

    /** AC-5: desktop at 1280dp → side menu. */
    @Test
    fun ac5WideDesktopRendersSideMenu() = runComposeUiTest {
        start()
        app(DeviceType.Desktop, 1280.dp, 800.dp)
        assertLayout(NavigationLayout.SideMenu)
    }

    /** AC-5: desktop at 800dp → rail. */
    @Test
    fun ac5MediumDesktopRendersRail() = runComposeUiTest {
        start()
        app(DeviceType.Desktop, 800.dp, 600.dp)
        assertLayout(NavigationLayout.NavigationRail)
    }

    /** AC-6: click and Enter navigate and only the chosen item is selected. */
    @Test
    fun ac6ClickAndEnterSelectOnlyThatItem() = runComposeUiTest {
        start()
        app(DeviceType.Desktop, 1024.dp, 768.dp)
        assertOnlySelected(TopLevelDestination.Home)
        item(TopLevelDestination.Library).performClick()
        waitForIdle()
        assertEquals(TopLevelDestination.Library, currentDestination())
        assertOnlySelected(TopLevelDestination.Library)

        item(TopLevelDestination.Settings).requestFocus()
        press(Key.Enter)
        assertEquals(TopLevelDestination.Settings, currentDestination())
        assertOnlySelected(TopLevelDestination.Settings)
    }

    private fun ComposeUiTest.assertOnlySelected(selected: TopLevelDestination) {
        TopLevelDestination.entries.forEach {
            if (it == selected) item(it).assertIsSelected() else item(it).assertIsNotSelected()
        }
    }

    /**
     * AC-7 (amended by navigation-restyle §3.8): on TV launch focus is in Home and the drawer is collapsed; Left
     * focuses the selected Home item, Down/Enter/Up work with the remote.
     */
    @Test
    fun ac7TvRemoteNavigation() = runComposeUiTest {
        start()
        app(DeviceType.Tv, 960.dp, 540.dp)
        TopLevelDestination.entries.forEach { item(it).assertIsNotFocused() }
        onNodeWithTag(NavigationAccountTestTag).assertIsNotFocused()
        // The fake feed is empty and Home focuses nothing: the app root holds focus (AC-16), not the drawer.
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasTestTag("home_empty")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(onAllNodes(isFocused()).fetchSemanticsNodes().isEmpty(), "nothing in the drawer is focused")
        assertEquals(72.dp, onNodeWithTag(NavigationDrawerPanelTestTag).getBoundsInRoot().width, "collapsed")
        // TV spacing audit (navigation-restyle §3.8): the first item starts inside the 27dp top safe area (was 8dp).
        val panelTop = onNodeWithTag(NavigationDrawerPanelTestTag).getBoundsInRoot().top
        val accountTop = onNodeWithTag(NavigationAccountTestTag).getBoundsInRoot().top
        assertTrue(accountTop - panelTop >= 27.dp, "drawer top inset ${accountTop - panelTop}")
        press(Key.DirectionLeft)
        item(TopLevelDestination.Home).assertIsFocused()
        press(Key.DirectionDown)
        item(TopLevelDestination.Search).assertIsFocused()
        press(Key.DirectionUp)
        item(TopLevelDestination.Home).assertIsFocused()
        // account-switcher AC-17: the account entry sits above Home; Up at the entry keeps focus.
        press(Key.DirectionUp)
        onNodeWithTag(NavigationAccountTestTag).assertIsFocused()
        press(Key.DirectionUp)
        onNodeWithTag(NavigationAccountTestTag).assertIsFocused()
        press(Key.DirectionDown)
        item(TopLevelDestination.Home).assertIsFocused()
        press(Key.DirectionDown)
        press(Key.Enter)
        assertEquals(TopLevelDestination.Search, currentDestination())
        item(TopLevelDestination.Search).assertIsSelected()
        // features-public AC-21: the real Search screen then puts focus into its query field.
        onNode(hasContentDescription("Search query")).assertIsFocused()
    }

    /**
     * AC-7 with features-public AC-15: the selected item's start focus never takes focus from a destination that has
     * already focused its own initial element (the side menu's effect used to run after it and win).
     */
    @Test
    fun ac7StartFocusDoesNotStealDestinationInitialFocus() = runComposeUiTest {
        start()
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(960.dp, 540.dp)) {
                TelvyAppContent(Modifier, DeviceType.Tv, nav) {
                    composable<HomeRoute> {
                        val requester = remember { FocusRequester() }
                        Box(Modifier.size(10.dp).testTag("content").initialFocus(requester).focusable())
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("content").assertIsFocused()
        item(TopLevelDestination.Home).assertIsNotFocused()
    }
}
