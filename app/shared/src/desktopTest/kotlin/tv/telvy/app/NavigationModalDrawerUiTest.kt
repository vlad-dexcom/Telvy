package tv.telvy.app

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.navigation.NavBackStackEntry
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.NavigationLayout
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyMotion
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.LibraryRoute
import tv.telvy.core.navigation.SearchRoute
import tv.telvy.core.navigation.SettingsRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.navigateToTopLevel
import tv.telvy.core.navigation.topLevelDestination
import tv.telvy.core.ui.component.LocalScreenBack
import tv.telvy.core.ui.component.ScreenBackHandlers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * navigation-restyle §3.8, the modal TV drawer: gradient scrim (AC-28…AC-30), Back (AC-31, AC-34), select (AC-35,
 * AC-36) and unchanged Desktop/phone chrome (AC-39).
 * 960×540 at density 1 (1dp = 1px); "X" is `home-0`, at the content's start edge.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
@Suppress("TooManyFunctions", "LargeClass") // One test per acceptance criterion, plus helpers.
internal class NavigationModalDrawerUiTest : NavigationRestyleUiTest() {
    private val medium = TelvyMotion().mediumMillis.toLong()
    private val midY = 270.dp
    private var xCompositions = 0
    private var xLayouts = 0

    /** C: one opaque colour over the whole content area, far from the scrim and the navigation colours. */
    private var fill = Color(0xFFC8C8C8)

    // Fixtures

    /** X (`home-0`) with composition and layout counters, then three more blocks; [initial] focuses X on start. */
    @Composable
    private fun FilledContent(prefix: String, initial: Boolean = false, initialIndex: Int = 0) {
        Box(Modifier.fillMaxSize().background(fill)) {
            Column(Modifier.testTag(prefix), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                repeat(4) { index -> Block("$prefix-$index", initial && index == initialIndex, counted = index == 0) }
            }
        }
    }

    @Composable
    private fun Block(tag: String, initial: Boolean, counted: Boolean) {
        if (counted) SideEffect { xCompositions++ }
        val requester = remember { FocusRequester() }
        val base = Modifier
            .testTag(tag)
            .layout { measurable, constraints ->
                if (counted) xLayouts++
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }
            .size(160.dp, 40.dp)
            .background(ContentProbe)
        Box(if (initial) base.initialFocus(requester).focusable() else base.focusable())
    }

    private lateinit var screenBack: ScreenBackHandlers

    /** [TelvyAppContent] with filled stand-ins; [search]/[library] replace those destinations. */
    private fun ComposeUiTest.modalShell(
        deviceType: DeviceType = DeviceType.Tv,
        search: @Composable () -> Unit = { FilledContent("search") },
        library: @Composable () -> Unit = { FilledContent("library") },
    ) {
        setContent {
            nav = rememberNavController()
            TelvyAppContent(Modifier, deviceType, nav, overlay = { screenBack = LocalScreenBack.current }) {
                composable<HomeRoute> { FilledContent("home", initial = true) }
                composable<SearchRoute> { search() }
                composable<LibraryRoute> { library() }
                composable<SettingsRoute> { FilledContent("settings") }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.keys(keys: List<Key>) {
        onRoot().performKeyInput { keys.forEach { pressKey(it) } }
    }

    private fun ComposeUiTest.panelWidth(): Dp = panel().bounds().width

    private fun ComposeUiTest.goTo(destination: TopLevelDestination) {
        runOnIdle { nav.navigateToTopLevel(destination) }
        waitForIdle()
    }

    private fun ComposeUiTest.current(): NavBackStackEntry = runOnIdle { nav.currentBackStackEntry!! }

    private fun ComposeUiTest.backStackSize(): Int = runOnIdle { nav.currentBackStack.value.size }

    private fun ComposeUiTest.destination(): TopLevelDestination? =
        runOnIdle { nav.currentDestination.topLevelDestination() }

    /** C composited with the scrim colour at a(x): 0.88 up to 240dp, then linear to 0.08 at the window's end. */
    private fun expectedScrim(x: Dp, end: Dp = 960.dp): Color = drawerScrimOver(fill, x, end)

    /** WCAG contrast ratio of two opaque colours. */
    private fun contrast(a: Color, b: Color): Float {
        val light = maxOf(a.luminance(), b.luminance())
        val dark = minOf(a.luminance(), b.luminance())
        return (light + 0.05f) / (dark + 0.05f)
    }

    /** How far a pixel is darkened from C (0 = no scrim). */
    private fun darkening(pixel: Color): Float = fill.red - pixel.red

    // AC-28

    /**
     * AC-28: collapsed: no scrim; expanded: the gradient over C at the sample points, flat at full strength under the
     * items (no panel background, §3.8), monotonic beyond 240dp, horizontal only.
     */
    @Test
    fun ac28GradientScrim() = runDesktopComposeUiTest(960, 540) {
        start()
        modalShell()
        onNodeWithTag("home-0").assertIsFocused()
        var pixels = WindowPixels(this)
        for (x in listOf(241, 300, 500, 700, 959)) {
            assertTrue(pixels[x.dp, midY].near(fill), "collapsed: C at x=$x")
        }

        keys(listOf(Key.DirectionLeft))
        waitForIdle()
        mainClock.advanceTimeBy(medium + 32)
        pixels = WindowPixels(this)
        val contentStart = 72.dp
        val width = 960.dp - contentStart
        val samples = listOf(
            241.dp,
            contentStart + width / 4,
            contentStart + width / 2,
            contentStart + width * 3 / 4,
            959.dp,
        )
        for (x in samples) {
            val pixel = pixels[x, midY]
            assertTrue(pixel.near(expectedScrim(x)), "x=$x: expected ${expectedScrim(x)}, was $pixel")
        }
        val eight = (0 until 8).map { 241.dp + (959.dp - 241.dp) * it / 7 }
        val luminance = eight.map { pixels[it, midY].luminance() }
        assertTrue(luminance.zipWithNext().all { (a, b) -> b > a }, "luminance increases toward the end: $luminance")
        for (x in eight) {
            assertEquals(pixels[x, 5.dp], pixels[x, midY], "top row at x=$x")
            assertEquals(pixels[x, 535.dp], pixels[x, midY], "bottom row at x=$x")
        }
        // No panel background: below the items the scrim's flat part covers C (content) and the window background.
        val underItems = pixels.all(androidx.compose.ui.unit.DpRect(80.dp, 400.dp, 236.dp, 536.dp))
        assertTrue(underItems.all { it.near(expectedScrim(150.dp)) }, "flat scrim over the content under the items")
        val underRail = pixels.all(androidx.compose.ui.unit.DpRect(4.dp, 400.dp, 68.dp, 536.dp))
        val railExpected = drawerScrimOver(NavColors.background, 30.dp)
        assertTrue(underRail.all { it.near(railExpected) }, "flat scrim over the window background under the rail")
    }

    /**
     * AC-28 (light content, worst case): over white content the background next to the drawer's labels gives the
     * label colours ≥ 4.5:1 and the focus ring ≥ 3:1.
     */
    @Test
    fun ac28ReadableOverLightContent() = runDesktopComposeUiTest(960, 540) {
        fill = Color.White
        start()
        modalShell()
        keys(listOf(Key.DirectionLeft))
        waitForIdle()
        mainClock.advanceTimeBy(medium + 32)
        // The 8dp gap between the Search and Library items, right of the content's blocks (x ≥ 232dp): white content.
        val search = item(TopLevelDestination.Search).bounds()
        val gapY = (search.bottom + item(TopLevelDestination.Library).bounds().top) / 2
        val behind = WindowPixels(this)[236.dp, gapY]
        assertTrue(behind.near(expectedScrim(236.dp)), "white content under the flat scrim: $behind")
        for ((name, color) in listOf(
            "onSurfaceVariant" to NavColors.onSurfaceVariant,
            "onSurface" to NavColors.onSurface,
            "primary" to NavColors.primary,
        )) {
            assertTrue(contrast(color, behind) >= 4.5f, "$name: ${contrast(color, behind)}:1")
        }
        assertTrue(contrast(NavColors.focusRing, behind) >= 3f, "focusRing: ${contrast(NavColors.focusRing, behind)}:1")
    }

    private fun ComposeUiTest.assertNoScrimWithItemFocused(deviceType: DeviceType, samples: List<Pair<Dp, Dp>>) {
        start()
        modalShell(deviceType)
        item(TopLevelDestination.Search).requestFocus()
        waitForIdle()
        mainClock.advanceTimeBy(medium + 32)
        val pixels = WindowPixels(this)
        for ((x, y) in samples) assertTrue(pixels[x, y].near(fill), "$deviceType: no scrim at ($x, $y)")
    }

    /**
     * AC-39 (guard, after the TV scrim is shown): Desktop rail and side menu and the phone bottom bar draw no scrim
     * with a navigation item focused.
     */
    @Test
    fun ac39DesktopAndPhoneHaveNoScrim() {
        runDesktopComposeUiTest(960, 540) {
            start()
            modalShell()
            keys(listOf(Key.DirectionLeft))
            waitForIdle()
            assertTrue(WindowPixels(this)[600.dp, midY].near(expectedScrim(600.dp)), "TV: the scrim is drawn")
        }
        org.koin.core.context.stopKoin()
        runDesktopComposeUiTest(800, 600) {
            assertNoScrimWithItemFocused(DeviceType.Desktop, listOf(400.dp to 400.dp, 780.dp to 300.dp))
        }
        org.koin.core.context.stopKoin()
        runDesktopComposeUiTest(1280, 800) {
            assertNoScrimWithItemFocused(DeviceType.Desktop, listOf(400.dp to 500.dp, 1260.dp to 400.dp))
        }
        org.koin.core.context.stopKoin()
        runDesktopComposeUiTest(360, 640) {
            assertNoScrimWithItemFocused(DeviceType.Phone, listOf(300.dp to 400.dp))
        }
    }

    // AC-29

    /**
     * AC-29: at x = 600dp the scrim rises monotonically while opening and falls while closing; Left then Right 5 times
     * without advancing the clock leaves no scrim once mediumMillis passed. AC-30: across open, every scrim frame and
     * close, the content's and X's bounds and X's layout/composition counts are unchanged.
     */
    @Test
    fun ac29ScrimFadesWithTheRevealAc30WithoutContentWork() = runDesktopComposeUiTest(960, 540) {
        start()
        modalShell()
        val host = onNodeWithTag("home").bounds()
        val x = onNodeWithTag("home-0").bounds()
        val layouts = xLayouts
        val compositions = xCompositions
        val assertNoContentWork = { frame: String ->
            assertEquals(host, onNodeWithTag("home").bounds(), "content bounds at $frame")
            assertEquals(x, onNodeWithTag("home-0").bounds(), "X bounds at $frame")
        }
        mainClock.autoAdvance = false
        keys(listOf(Key.DirectionLeft))
        val opening = (0..14).map {
            mainClock.advanceTimeByFrame()
            assertNoContentWork("open frame $it")
            darkening(WindowPixels(this)[600.dp, midY])
        }
        assertTrue(opening.zipWithNext().all { (a, b) -> b >= a }, "rises: $opening")
        assertTrue(opening.first() < opening.last(), "fades in, not at once: $opening")
        assertTrue(WindowPixels(this)[600.dp, midY].near(expectedScrim(600.dp)), "full after the reveal")

        keys(listOf(Key.DirectionRight))
        val closing = (0..14).map {
            mainClock.advanceTimeByFrame()
            assertNoContentWork("close frame $it")
            darkening(WindowPixels(this)[600.dp, midY])
        }
        assertTrue(closing.zipWithNext().all { (a, b) -> b <= a }, "falls: $closing")
        assertTrue(WindowPixels(this)[600.dp, midY].near(fill), "gone after the collapse")
        assertEquals(layouts, xLayouts, "X was laid out again")
        assertEquals(compositions, xCompositions, "X was recomposed")

        repeat(5) { keys(listOf(Key.DirectionLeft, Key.DirectionRight)) }
        mainClock.advanceTimeBy(medium + 32)
        val pixels = WindowPixels(this)
        for (px in listOf(241, 400, 600, 959)) assertTrue(pixels[px.dp, midY].near(fill), "fast L/R: scrim at x=$px")
        onNodeWithTag("home-0").assertIsFocused()
    }

    /** AC-29: with reduced motion the scrim is full in the first frame after focus enters, gone after it leaves. */
    @Test
    fun ac29ReducedMotionSnapsTheScrim() = runDesktopComposeUiTest(960, 540) {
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
                        Box(Modifier.weight(1f).fillMaxSize().background(fill)) {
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
        assertTrue(WindowPixels(this)[600.dp, midY].near(expectedScrim(600.dp)), "full in the first frame")
        keys(listOf(Key.DirectionRight))
        mainClock.advanceTimeByFrame()
        assertTrue(WindowPixels(this)[600.dp, midY].near(fill), "gone in the first frame")
    }

    // AC-31

    private fun ComposeUiTest.openOnSearchThenLibraryItem() {
        goTo(TopLevelDestination.Search)
        onNodeWithTag("search-0").requestFocus()
        waitForIdle()
        keys(listOf(Key.DirectionLeft, Key.DirectionDown))
        waitForIdle()
        item(TopLevelDestination.Library).assertIsFocused()
    }

    /** AC-31: Left, Down to Library, Back: X has focus, 72dp in the next frame, no pop, same selection. */
    @Test
    fun ac31BackClosesTheDrawer() = runDesktopComposeUiTest(960, 540) {
        start()
        modalShell()
        openOnSearchThenLibraryItem()
        val entry = current()
        val size = backStackSize()
        mainClock.autoAdvance = false
        keys(listOf(Key.Back))
        mainClock.advanceTimeByFrame()
        onNodeWithTag("search-0").assertIsFocused()
        assertNear(72.dp, panelWidth(), "panel")
        mainClock.autoAdvance = true
        waitForIdle()
        assertSame(entry, current(), "nothing popped")
        assertEquals(size, backStackSize())
        item(TopLevelDestination.Search).assertIsSelected()
    }

    /** AC-31: a held Back (auto-repeated KeyDowns, one KeyUp) closes the drawer once and pops nothing. */
    @Test
    fun ac31HeldBackClosesOnce() = runDesktopComposeUiTest(960, 540) {
        start()
        modalShell()
        openOnSearchThenLibraryItem()
        val entry = current()
        repeat(4) {
            onRoot().performKeyPress(KeyEvent(Key.Back, KeyEventType.KeyDown))
            mainClock.advanceTimeBy(50)
        }
        onRoot().performKeyPress(KeyEvent(Key.Back, KeyEventType.KeyUp))
        waitForIdle()
        onNodeWithTag("search-0").assertIsFocused()
        assertSame(entry, current(), "nothing popped")
        assertNear(72.dp, panelWidth(), "panel")
    }

    // AC-34

    /**
     * AC-35: selecting a destination with nothing focusable leaves focus on its item, the drawer expanded. AC-34:
     * Back there is consumed: focus and drawer stay, no pop (key and platform path).
     */
    @Test
    fun ac35NothingFocusableAc34BackStays() = runDesktopComposeUiTest(960, 540) {
        start()
        modalShell(library = { Box(Modifier.fillMaxSize().background(fill)) })
        keys(listOf(Key.DirectionLeft, Key.DirectionDown, Key.DirectionDown))
        waitForIdle()
        keys(listOf(Key.Enter))
        waitForIdle()
        assertEquals(TopLevelDestination.Library, destination())
        item(TopLevelDestination.Library).assertIsFocused()
        assertNear(240.dp, panelWidth(), "expanded")
        val entry = current()
        keys(listOf(Key.Back))
        waitForIdle()
        item(TopLevelDestination.Library).assertIsFocused()
        assertNear(240.dp, panelWidth(), "drawer stays expanded")
        assertSame(entry, current(), "nothing popped")
        // The platform path consumes it too.
        assertTrue(runOnIdle { screenBack.handleBack() }, "the drawer's screen step took the platform Back")
        waitForIdle()
        item(TopLevelDestination.Library).assertIsFocused()
        assertSame(entry, current())
    }

    // AC-35

    /**
     * AC-35: Enter on Library shows it and focuses its default entry; the drawer closes, no scrim afterwards. Then a
     * destination that focuses its own initial element (Search: its third block) keeps that focus.
     */
    @Test
    fun ac35SelectFocusesTheNewDestination() = runDesktopComposeUiTest(960, 540) {
        start()
        modalShell(search = { FilledContent("search", initial = true, initialIndex = 2) })
        keys(listOf(Key.DirectionLeft, Key.DirectionDown, Key.DirectionDown))
        waitForIdle()
        item(TopLevelDestination.Library).assertIsFocused()
        keys(listOf(Key.Enter))
        waitForIdle()
        assertEquals(TopLevelDestination.Library, destination())
        onNodeWithTag("library-0").assertIsFocused()
        assertNear(72.dp, panelWidth(), "collapsed")
        mainClock.advanceTimeBy(medium + 32)
        assertTrue(WindowPixels(this)[600.dp, midY].near(fill), "no scrim")

        keys(listOf(Key.DirectionLeft, Key.DirectionUp))
        waitForIdle()
        item(TopLevelDestination.Search).assertIsFocused()
        keys(listOf(Key.Enter))
        waitForIdle()
        assertEquals(TopLevelDestination.Search, destination())
        onNodeWithTag("search-2").assertIsFocused()
        assertNear(72.dp, panelWidth(), "collapsed")
    }

    // AC-36

    /** AC-36: Enter on the selected Home item focuses X again; the back stack entry is the same instance. */
    @Test
    fun ac36SelectingTheSelectedDestinationRestores() = runDesktopComposeUiTest(960, 540) {
        start()
        modalShell()
        onNodeWithTag("home-1").requestFocus()
        waitForIdle()
        val entry = current()
        keys(listOf(Key.DirectionLeft))
        waitForIdle()
        item(TopLevelDestination.Home).assertIsFocused()
        keys(listOf(Key.Enter))
        waitForIdle()
        onNodeWithTag("home-1").assertIsFocused()
        assertSame(entry, current(), "no navigation")
        assertNear(72.dp, panelWidth(), "collapsed")
    }
}
