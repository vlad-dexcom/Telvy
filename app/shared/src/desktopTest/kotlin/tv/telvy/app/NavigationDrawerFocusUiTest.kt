package tv.telvy.app

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.NavigationLayout
import tv.telvy.core.designsystem.theme.TelvyMotion
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.navigateToTopLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** navigation-restyle §3.4: the TV drawer overlay (AC-11…AC-16) and focus entry/exit (AC-17…AC-21). */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion, plus helpers.
internal class NavigationDrawerFocusUiTest : NavigationRestyleUiTest() {
    private val panelY = 480.dp // Below the last item: only the panel background or the content's padding.

    private fun ComposeUiTest.assertCollapsed() {
        assertNear(72.dp, navigation(NavigationLayout.SideMenu).bounds().width, "navigation node")
        assertNear(72.dp, panel().bounds().width, "panel")
    }

    private fun ComposeUiTest.assertExpandedLayout() {
        assertNear(72.dp, navigation(NavigationLayout.SideMenu).bounds().width, "navigation node")
        assertNear(240.dp, panel().bounds().width, "panel")
    }

    private fun ComposeUiTest.keys(keys: List<Key>) {
        onRoot().performKeyInput { keys.forEach { pressKey(it) } }
    }

    /** AC-11: collapsed with focus in the content: node and panel 72dp, labels not drawn but in semantics. */
    @Test
    fun ac11CollapsedDrawerIsIconOnly() = runDesktopComposeUiTest(960, 540) {
        start()
        shell(DeviceType.Tv, homeInitialFocus = true)
        onNodeWithTag("home-0").assertIsFocused()
        assertCollapsed()
        val pixels = WindowPixels(this)
        // The content padding at x = 100 shows the background, not the panel.
        assertTrue(pixels[100.dp, panelY].near(NavColors.background), "x=100 is content while collapsed")
        TopLevelDestination.entries.forEachIndexed { index, destination ->
            item(destination).assertTextEquals(listOf("Home", "Search", "Library", "Settings")[index])
            val bounds = item(destination).bounds()
            assertNear(56.dp, bounds.width, "collapsed item width")
            // Right of the 32dp icon (x 20…52) only the window background (§3.8: no rail background): no label.
            val right = pixels.all(DpRect(53.dp, bounds.top, bounds.right, bounds.bottom))
            assertTrue(right.all { it.near(NavColors.background) }, "no label drawn for $destination")
        }
    }

    /** AC-12: focus in the navigation lays the panel out at 240dp next frame and draws it over the content. */
    @Test
    fun ac12ExpandedDrawerOverlaysTheContent() = runDesktopComposeUiTest(960, 540) {
        start()
        shell(DeviceType.Tv, homeInitialFocus = true)
        mainClock.autoAdvance = false
        keys(listOf(Key.DirectionLeft))
        mainClock.advanceTimeByFrame()
        item(TopLevelDestination.Home).assertIsFocused()
        assertExpandedLayout()
        mainClock.advanceTimeBy(TelvyMotion().mediumMillis.toLong() + 32)
        val pixels = WindowPixels(this)
        // §3.8: no panel background; the drawer's scrim covers the content up to 240dp at full strength.
        val scrimmed = drawerScrimOver(NavColors.background, 230.dp)
        assertTrue(pixels[100.dp, panelY].near(scrimmed), "drawer scrim at x=100")
        assertTrue(pixels[230.dp, panelY].near(scrimmed), "drawer scrim at x=230")
        assertExpandedLayout()
    }

    /** AC-13: content bounds never change and the reveal frames never relayout the content. */
    @Test
    fun ac13RevealDoesNotReflowTheContent() = runDesktopComposeUiTest(960, 540) {
        start()
        shell(DeviceType.Tv, homeInitialFocus = true)
        val host = onNodeWithTag("home").bounds()
        val element = onNodeWithTag("home-1").bounds()
        mainClock.autoAdvance = false
        val layouts = contentLayouts["home-1"]
        keys(listOf(Key.DirectionLeft))
        repeat(16) {
            mainClock.advanceTimeByFrame()
            assertEquals(host, onNodeWithTag("home").bounds(), "content bounds at frame $it")
            assertEquals(element, onNodeWithTag("home-1").bounds(), "element bounds at frame $it")
        }
        assertExpandedLayout()
        assertEquals(layouts, contentLayouts["home-1"], "the reveal relaid out the content")
        keys(listOf(Key.DirectionRight))
        repeat(16) {
            mainClock.advanceTimeByFrame()
            assertEquals(element, onNodeWithTag("home-1").bounds(), "element bounds at collapse frame $it")
        }
        assertEquals(layouts, contentLayouts["home-1"], "the collapse relaid out the content")
    }

    /** AC-14: focus in → expanded, focus out → 72dp next frame; fast Left/Right ends collapsed in the content. */
    @Test
    fun ac14ExpansionFollowsFocus() = runDesktopComposeUiTest(960, 540) {
        start()
        shell(DeviceType.Tv, homeInitialFocus = true)
        mainClock.autoAdvance = false
        keys(listOf(Key.DirectionLeft))
        mainClock.advanceTimeByFrame()
        assertExpandedLayout()
        keys(listOf(Key.DirectionRight))
        mainClock.advanceTimeByFrame()
        assertCollapsed()
        onNodeWithTag("home-0").assertIsFocused()

        repeat(5) { keys(listOf(Key.DirectionLeft, Key.DirectionRight)) }
        mainClock.advanceTimeByFrame()
        assertCollapsed()
        onNodeWithTag("home-0").assertIsFocused()
        mainClock.advanceTimeBy(TelvyMotion().mediumMillis.toLong() + 32)
        assertTrue(WindowPixels(this)[100.dp, panelY].near(NavColors.background), "no stale expanded reveal")
    }

    /** AC-15: with reduced motion the panel is fully drawn in the first frame after focus enters and leaves. */
    @Test
    fun ac15ReducedMotionSnaps() = runDesktopComposeUiTest(960, 540) {
        val contentRequester = FocusRequester()
        setContent {
            TelvyRoot(deviceType = DeviceType.Tv) {
                TelvyTheme(motion = TelvyMotion(reduced = true)) {
                    Row(Modifier.fillMaxSize()) {
                        TopLevelNavigation(
                            layout = NavigationLayout.SideMenu,
                            selected = TopLevelDestination.Home,
                            onSelect = {},
                            collapsible = true,
                            contentFocusRequester = contentRequester,
                        )
                        Box(Modifier.fillMaxHeight().size(200.dp)) {
                            Box(Modifier.size(100.dp).testTag("content").focusRequester(contentRequester).focusable())
                        }
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("content").requestFocus()
        waitForIdle()
        mainClock.autoAdvance = false
        keys(listOf(Key.DirectionLeft))
        mainClock.advanceTimeByFrame()
        item(TopLevelDestination.Home).assertIsFocused()
        var pixels = WindowPixels(this)
        val scrimmed = drawerScrimOver(NavColors.background, 230.dp, end = 960.dp)
        assertTrue(pixels[230.dp, panelY].near(scrimmed), "fully drawn in the first frame")
        keys(listOf(Key.DirectionRight))
        mainClock.advanceTimeByFrame()
        onNodeWithTag("content").assertIsFocused()
        pixels = WindowPixels(this)
        assertTrue(pixels[230.dp, panelY].near(NavColors.background), "collapsed in the first frame")
        assertTrue(pixels[60.dp, panelY].near(NavColors.background), "the rail has no background (§3.8)")
    }

    /**
     * AC-16 (amended by §3.8): a start destination that focuses nothing leaves the root focused and the drawer
     * collapsed; the first Left opens the drawer on the selected item, the first Down enters the content instead.
     */
    @Test
    fun ac16StartFocusStaysInTheContent() = runDesktopComposeUiTest(960, 540) {
        start()
        shell(DeviceType.Tv)
        TopLevelDestination.entries.forEach { item(it).assertIsNotFocused() }
        assertCollapsed()
        keys(listOf(Key.DirectionLeft))
        item(TopLevelDestination.Home).assertIsFocused()
        assertExpandedLayout()
    }

    /** AC-16: from the root, the first Down focuses the destination's first element; the drawer stays collapsed. */
    @Test
    fun ac16FirstDownFromTheRootEntersTheContent() = runDesktopComposeUiTest(960, 540) {
        start()
        shell(DeviceType.Tv)
        keys(listOf(Key.DirectionDown))
        onNodeWithTag("home-0").assertIsFocused()
        assertCollapsed()
    }

    /** AC-16: the `ac7StartFocusDoesNotStealDestinationInitialFocus` setup keeps the drawer collapsed. */
    @Test
    fun ac16DestinationStartFocusKeepsDrawerCollapsed() = runDesktopComposeUiTest(960, 540) {
        start()
        shell(DeviceType.Tv, homeInitialFocus = true)
        onNodeWithTag("home-0").assertIsFocused()
        assertCollapsed()
    }

    private fun ComposeUiTest.assertTrapped() {
        val first = TopLevelDestination.entries.first()
        val last = TopLevelDestination.entries.last()
        item(first).requestFocus()
        press(Key.DirectionUp)
        item(first).assertIsFocused()
        repeat(TopLevelDestination.entries.size) { press(Key.DirectionDown) }
        item(last).assertIsFocused()
        press(Key.DirectionDown)
        item(last).assertIsFocused()
    }

    /** AC-17 (TV): Up/Down trap in the drawer entered from the content (collapsed, then expanded). */
    @Test
    fun ac17TvDrawerTrapsUpDown() = runDesktopComposeUiTest(960, 540) {
        start()
        shell(DeviceType.Tv, homeInitialFocus = true)
        press(Key.DirectionLeft)
        item(TopLevelDestination.Home).assertIsFocused()
        press(Key.DirectionUp)
        item(TopLevelDestination.Home).assertIsFocused()
        assertTrapped()
        assertExpandedLayout()
    }

    /** AC-17 (Desktop): Up/Down trap in the rail and the side menu. */
    @Test
    fun ac17DesktopRailTrapsUpDown() = runDesktopComposeUiTest(800, 600) {
        start()
        shell(DeviceType.Desktop)
        navigation(NavigationLayout.NavigationRail).assertExists()
        assertTrapped()
    }

    @Test
    fun ac17DesktopSideMenuTrapsUpDown() = runDesktopComposeUiTest(1280, 800) {
        start()
        shell(DeviceType.Desktop)
        navigation(NavigationLayout.SideMenu).assertExists()
        assertTrapped()
    }

    private fun ComposeUiTest.leftLandsOnSelected() {
        runOnIdle { nav.navigateToTopLevel(TopLevelDestination.Library) }
        waitForIdle()
        onNodeWithTag("library-1").requestFocus()
        press(Key.DirectionLeft)
        item(TopLevelDestination.Library).assertIsFocused()
        press(Key.DirectionDown)
        item(TopLevelDestination.Settings).assertIsFocused()
        press(Key.DirectionRight)
        onNodeWithTag("library-1").assertIsFocused()
        press(Key.DirectionLeft)
        item(TopLevelDestination.Library).assertIsFocused()
    }

    /** AC-18 (TV): Left from the content lands on the selected item, not the last focused one. */
    @Test
    fun ac18TvLeftLandsOnSelected() = runDesktopComposeUiTest(960, 540) {
        start()
        shell(DeviceType.Tv)
        leftLandsOnSelected()
    }

    /** AC-18 (Desktop rail and side menu). */
    @Test
    fun ac18DesktopRailLeftLandsOnSelected() = runDesktopComposeUiTest(800, 600) {
        start()
        shell(DeviceType.Desktop)
        leftLandsOnSelected()
    }

    @Test
    fun ac18DesktopSideMenuLeftLandsOnSelected() = runDesktopComposeUiTest(1280, 800) {
        start()
        shell(DeviceType.Desktop)
        leftLandsOnSelected()
    }

    private fun ComposeUiTest.rightReturnsToContent() {
        onNodeWithTag("home-2").requestFocus()
        press(Key.DirectionLeft)
        item(TopLevelDestination.Home).assertIsFocused()
        // Down to Search: the element beside it (home-0/1 under the overlay) was never focused before.
        press(Key.DirectionDown)
        press(Key.DirectionRight)
        onNodeWithTag("home-2").assertIsFocused()
        TopLevelDestination.entries.forEach { destination ->
            item(destination).requestFocus()
            press(Key.DirectionRight)
            onNodeWithTag("home-2").assertIsFocused()
        }
    }

    /** AC-19 (TV, expanded drawer): Right returns to the element focused before entering the navigation. */
    @Test
    fun ac19TvRightReturnsToContent() = runDesktopComposeUiTest(960, 540) {
        start()
        shell(DeviceType.Tv)
        rightReturnsToContent()
    }

    /** AC-19 (Desktop side menu). */
    @Test
    fun ac19DesktopRightReturnsToContent() = runDesktopComposeUiTest(1280, 800) {
        start()
        shell(DeviceType.Desktop)
        rightReturnsToContent()
    }

    /** AC-19: with nothing focusable in the destination, Right keeps focus on the item. */
    @Test
    fun ac19RightWithoutFocusableContentStays() = runDesktopComposeUiTest(960, 540) {
        start()
        shell(DeviceType.Tv, settings = { Box(Modifier.fillMaxSize()) })
        item(TopLevelDestination.Settings).requestFocus()
        press(Key.Enter)
        item(TopLevelDestination.Settings).assertIsSelected()
        item(TopLevelDestination.Settings).requestFocus()
        press(Key.DirectionRight)
        item(TopLevelDestination.Settings).assertIsFocused()
    }

    /** AC-20: requestFocus() and a click focus that item; no redirect to the selected item. */
    @Test
    fun ac20ExplicitFocusIsNotRedirected() = runDesktopComposeUiTest(960, 540) {
        start()
        shell(DeviceType.Tv, homeInitialFocus = true)
        item(TopLevelDestination.Settings).requestFocus()
        item(TopLevelDestination.Settings).assertIsFocused()
        onNodeWithTag("home-0").requestFocus()
        waitForIdle()
        mainClock.autoAdvance = false
        item(TopLevelDestination.Library).performClick()
        mainClock.advanceTimeByFrame()
        item(TopLevelDestination.Library).assertIsSelected()
        item(TopLevelDestination.Library).assertIsFocused()
        // §3.8 (AC-35): once Library is shown, the select moves focus into it.
        mainClock.autoAdvance = true
        waitForIdle()
        onNodeWithTag("library-0").assertIsFocused()
    }

    /** AC-21: phone bottom bar with a keyboard: Left/Right stay inside at its ends, Up enters the content. */
    @Test
    fun ac21BottomBarKeys() = runDesktopComposeUiTest(360, 640) {
        start()
        shell(DeviceType.Phone)
        item(TopLevelDestination.Home).requestFocus()
        press(Key.DirectionLeft)
        item(TopLevelDestination.Home).assertIsFocused()
        repeat(3) { press(Key.DirectionRight) }
        item(TopLevelDestination.Settings).assertIsFocused()
        press(Key.DirectionRight)
        item(TopLevelDestination.Settings).assertIsFocused()
        // Geometric: the block nearest to the bar, even though home-0 had focus before (no restore on Up).
        onNodeWithTag("home-0").requestFocus()
        item(TopLevelDestination.Home).requestFocus()
        press(Key.DirectionUp)
        onNodeWithTag("home-3").assertIsFocused()
    }

    /**
     * AC-22: the NavHost container restores focus only for Right from the navigation; a destination's own
     * `requestFocus()` (initial focus, `FocusMemory`) is never redirected to the element focused before Left.
     */
    @Test
    fun ac22ContentRestoreDoesNotOverrideDestinationFocus() = runDesktopComposeUiTest(960, 540) {
        start()
        shell(DeviceType.Tv, homeInitialFocus = true)
        onNodeWithTag("home-2").requestFocus()
        press(Key.DirectionLeft)
        item(TopLevelDestination.Home).assertIsFocused()
        onNodeWithTag("home-1").requestFocus()
        onNodeWithTag("home-1").assertIsFocused()
        assertCollapsed()
    }
}
