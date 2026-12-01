package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.koin.dsl.module
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.navigateToTopLevel
import tv.telvy.core.ui.component.LocalScreenBack
import tv.telvy.core.ui.component.ScreenBackHandlers
import tv.telvy.data.youtube.api.ContinueWatchingItem
import tv.telvy.data.youtube.api.ContinueWatchingSource
import tv.telvy.data.youtube.api.ContinueWatchingState
import tv.telvy.data.youtube.api.WatchProgress
import tv.telvy.data.youtube.testing.FakeContinueWatchingSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** continue-watching AC-23 (TelvyApp, TV): Back from the player restores focus by the played video. */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion, plus helpers.
class TelvyAppContinueWatchingUiTest : TelvyAppUiTest() {
    private val rows = FakeContinueWatchingSource()

    private fun item(n: Int) = ContinueWatchingItem(
        video = Video(
            id = VideoId("w" + n.toString().padStart(10, '0')),
            title = "Unfinished $n",
            channel = ChannelRef(ChannelId("UC" + "c".repeat(22)), "Channel"),
            duration = 10.minutes,
            viewCount = null,
            publishedAt = null,
            thumbnails = emptyList(),
            isLive = false,
        ),
        progress = WatchProgress(0.3f, 180.seconds),
        removal = null,
    )

    private fun ready(vararg n: Int) = ContinueWatchingState.Ready(null, n.map(::item))

    private fun tag(n: Int) = "home_cw_card_" + item(n).video.id.value

    private fun ComposeUiTest.openSecondCardInThePlayer() {
        start(module { single<ContinueWatchingSource> { rows } })
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(1280.dp, 720.dp)) {
                TelvyAppContent(Modifier, DeviceType.Tv, nav) {
                    appDestinations(nav)
                    composable<PlayerRoute> { BasicText("player") }
                }
            }
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasTestTag(tag(1))).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        onNodeWithTag(tag(1)).assertIsFocused()
        press(Key.DirectionRight)
        onNodeWithTag(tag(2)).assertIsFocused()
        press(Key.Enter)
        assertTrue(runOnIdle { nav.currentDestination?.hasRoute<PlayerRoute>() == true })
    }

    /** AC-23: card 2 → player → Back with the video moved to the front: focus is on it at its new index. */
    @Test
    fun ac23BackFocusesThePlayedVideoAtItsNewIndex() = runDesktopComposeUiTest(1280, 720) {
        rows.state.value = ready(1, 2, 3)
        openSecondCardInThePlayer()
        rows.state.value = ready(2, 1, 3)
        press(Key.Back)
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasTestTag(tag(2))).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        onNodeWithTag(tag(2)).assertIsFocused()
    }

    /** AC-23: the played video was finished and dropped: the "after removal" rule (the card now at its index). */
    @Test
    fun ac23BackAfterTheVideoWasDroppedFollowsTheRemovalRule() = runDesktopComposeUiTest(1280, 720) {
        rows.state.value = ready(1, 2, 3)
        openSecondCardInThePlayer()
        rows.state.value = ready(1, 3)
        press(Key.Back)
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasTestTag(tag(3))).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        onNodeWithTag(tag(3)).assertIsFocused()
    }

    /** AC-28: while the item menu is open, the app's root key handlers (voice search, Back to pop) do nothing. */
    @Test
    fun ac28RootKeysIgnoredWhileTheMenuIsOpen() = runDesktopComposeUiTest(1280, 720) {
        rows.state.value = ready(1, 2)
        start(module { single<ContinueWatchingSource> { rows } })
        app(DeviceType.Tv, 1280.dp, 720.dp)
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasTestTag(tag(1))).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        onNodeWithTag(tag(1)).assertIsFocused()
        press(Key.Menu)
        assertTrue(onAllNodes(hasText("Remove from watch history")).fetchSemanticsNodes().isNotEmpty())
        press(Key.Search)
        assertEquals(TopLevelDestination.Home, currentDestination())
        assertTrue(onAllNodes(hasText("Remove from watch history")).fetchSemanticsNodes().isNotEmpty())
        press(Key.Back)
        assertTrue(onAllNodes(hasText("Remove from watch history")).fetchSemanticsNodes().isEmpty())
        assertEquals(TopLevelDestination.Home, currentDestination())
        onNodeWithTag(tag(1)).assertIsFocused()
    }

    // navigation-restyle §3.8 (modal TV drawer)

    private lateinit var screenBack: ScreenBackHandlers

    private fun ComposeUiTest.tvHome() {
        start(module { single<ContinueWatchingSource> { rows } })
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(960.dp, 540.dp)) {
                TelvyAppContent(Modifier, DeviceType.Tv, nav, overlay = { screenBack = LocalScreenBack.current }) {
                    appDestinations(nav)
                }
            }
        }
    }

    private fun ComposeUiTest.anyNavigationItemFocused(): Boolean = TopLevelDestination.entries.any {
        onAllNodes(hasTestTag(navigationItemTestTag(it)) and isFocused()).fetchSemanticsNodes().isNotEmpty()
    }

    private fun ComposeUiTest.panelWidth() = onNodeWithTag(NavigationDrawerPanelTestTag).getBoundsInRoot().width

    /** Frame by frame (real time for the view model) until [done]: the drawer never takes focus or expands. */
    private fun ComposeUiTest.framesUntil(done: () -> Boolean) {
        mainClock.autoAdvance = false
        repeat(LaunchFrames) {
            mainClock.advanceTimeByFrame()
            assertFalse(anyNavigationItemFocused(), "a navigation item was focused at frame $it")
            assertEquals(72.dp, panelWidth(), "the drawer expanded at frame $it")
            if (done()) {
                mainClock.autoAdvance = true
                return
            }
            Thread.sleep(2)
        }
        mainClock.autoAdvance = true
        assertTrue(done(), "condition not met")
    }

    private fun ComposeUiTest.focused(tag: String): Boolean =
        onAllNodes(hasTestTag(tag) and isFocused()).fetchSemanticsNodes().isNotEmpty()

    /**
     * AC-42: a row arriving after the feed gets the launch focus, and a row Ready before the feed too; the drawer
     * stays collapsed and no navigation item is focused at any frame.
     */
    @Test
    fun ac42LaunchFocusLandsOnTheRow() {
        runDesktopComposeUiTest(960, 540) {
            tvHome()
            framesUntil { onAllNodes(hasTestTag("home_root")).fetchSemanticsNodes().isNotEmpty() }
            rows.state.value = ready(1, 2)
            framesUntil { focused(tag(1)) }
        }
        org.koin.core.context.stopKoin()
        rows.state.value = ready(1, 2)
        runDesktopComposeUiTest(960, 540) {
            tvHome()
            framesUntil { focused(tag(1)) }
            onNodeWithTag(tag(1)).assertIsFocused()
        }
    }

    /** AC-42: Left while the row settles opens the drawer; the row arriving then never steals focus; Right enters. */
    @Test
    fun ac42LeftWhileSettlingKeepsTheDrawer() = runDesktopComposeUiTest(960, 540) {
        tvHome()
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasTestTag("home_root")).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        press(Key.DirectionLeft)
        item(TopLevelDestination.Home).assertIsFocused()
        assertEquals(240.dp, panelWidth(), "expanded")
        rows.state.value = ready(1, 2)
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasTestTag(tag(1))).fetchSemanticsNodes().isNotEmpty() }
        Thread.sleep(300)
        waitForIdle()
        item(TopLevelDestination.Home).assertIsFocused()
        press(Key.DirectionRight)
        onNodeWithTag(tag(1)).assertIsFocused()
    }

    /**
     * §3.8 "Back" (review): on every top-level destination of the real app, the open drawer is the only active screen
     * Back step. One platform Back closes it (focus back in the content) and leaves no step for a second one.
     */
    @Test
    fun drawerIsTheOnlyActiveScreenBackStep() = runDesktopComposeUiTest(960, 540) {
        rows.state.value = ready(1, 2)
        tvHome()
        waitUntil(timeoutMillis = 5_000) { focused(tag(1)) }
        for (destination in TopLevelDestination.entries) {
            runOnIdle { nav.navigateToTopLevel(destination) }
            waitForIdle()
            // Into the content (Settings: its pane, whose own Back step needs pane focus), then Left to the drawer.
            press(Key.DirectionDown)
            press(Key.DirectionRight)
            repeat(DrawerLefts) { if (!focused(navigationItemTestTag(destination))) press(Key.DirectionLeft) }
            item(destination).assertIsFocused()
            assertTrue(runOnIdle { screenBack.isActive }, "$destination: the drawer's step is active")
            assertTrue(runOnIdle { screenBack.handleBack() }, "$destination: the drawer took the platform Back")
            waitForIdle()
            assertEquals(72.dp, panelWidth(), "$destination: closed")
            assertFalse(runOnIdle { screenBack.isActive }, "$destination: another screen step was active")
        }
    }

    private companion object {
        const val LaunchFrames = 600
        const val DrawerLefts = 4
    }
}
