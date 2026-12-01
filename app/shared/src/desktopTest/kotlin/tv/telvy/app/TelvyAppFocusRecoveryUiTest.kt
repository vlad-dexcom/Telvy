package tv.telvy.app

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.koin.dsl.module
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.ChannelRoute
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.VideoRoute
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContinueWatchingItem
import tv.telvy.data.youtube.api.ContinueWatchingSource
import tv.telvy.data.youtube.api.ContinueWatchingState
import tv.telvy.data.youtube.api.WatchProgress
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import tv.telvy.data.youtube.testing.FakeContinueWatchingSource
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * navigation-restyle §3.7: the TV app always has a focused node the D-pad can move from (AC-26), also under random
 * D-pad, OK, long OK, Menu, Back and Continue watching changes (AC-27).
 */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // Three tests plus the fuzz steps and checks.
class TelvyAppFocusRecoveryUiTest : TelvyAppUiTest() {
    private val rows = FakeContinueWatchingSource()
    private var appHasFocus = false

    private fun item(n: Int) = ContinueWatchingItem(
        video = Video(
            id = VideoId("f" + n.toString().padStart(10, '0')),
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

    private fun ComposeUiTest.launch(auth: SwitchingAuth? = null) {
        rows.state.value = ContinueWatchingState.Ready(null, (1..4).map(::item))
        start(
            module {
                single<ContinueWatchingSource> { rows }
                if (auth != null) {
                    single<AuthRepository> { auth }
                    single<AuthenticatedYouTube> { FakeAuthenticatedYouTube() }
                }
            },
        )
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(1280.dp, 720.dp).onFocusChanged { appHasFocus = it.hasFocus }) {
                TelvyAppContent(Modifier, DeviceType.Tv, nav) {
                    appDestinations(nav)
                    composable<PlayerRoute> {
                        val focus = remember { FocusRequester() }
                        Box(Modifier.fillMaxSize().initialFocus(focus).focusable()) { BasicText("player") }
                    }
                    // Home's item menu opens the channel (video-card-menu): a destination with its own initial focus.
                    composable<ChannelRoute> {
                        val focus = remember { FocusRequester() }
                        Box(Modifier.fillMaxSize().initialFocus(focus).focusable()) { BasicText("channel") }
                    }
                    // A detail destination that focuses nothing by itself: FallbackFocus gives the app root focus.
                    composable<VideoRoute> {
                        Column {
                            Box(Modifier.size(100.dp).testTag("detail-a").focusable())
                            Box(Modifier.size(100.dp).testTag("detail-b").focusable())
                        }
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.key(key: Key, long: Boolean = false) {
        onRoot().performKeyInput {
            if (long) withKeyDown(key) { advanceEventTime(LongPressMillis) } else pressKey(key)
        }
        waitForIdle()
    }

    private fun ComposeUiTest.settle() {
        repeat(SettleFrames) { mainClock.advanceTimeByFrame() }
        waitForIdle()
    }

    private fun ComposeUiTest.focusedNodes() = onAllNodes(isFocused()).fetchSemanticsNodes()

    /** AC-26: the app root holds focus (the destination focused nothing); the first D-pad key enters the content. */
    @Test
    fun ac26DpadEntersTheContentWhileTheAppRootHoldsFocus() = runDesktopComposeUiTest(1280, 720) {
        launch()
        runOnIdle { nav.navigate(VideoRoute("v")) }
        waitForIdle()
        settle()
        assertTrue(appHasFocus, "the app root took focus")
        assertTrue(focusedNodes().isEmpty(), "no content node is focused yet")
        key(Key.DirectionDown)
        onNodeWithTag("detail-a").assertIsFocused()
        key(Key.DirectionDown)
        onNodeWithTag("detail-b").assertIsFocused()
    }

    /**
     * The app holds focus and a focused node is placed; with no focused node (the app root holds focus), a D-pad key
     * focuses one.
     */
    private fun ComposeUiTest.assertFocusAlive(trace: List<String>) {
        settle()
        val where = { "after: ${trace.takeLast(TraceTail)}" }
        if (!appHasFocus) fail("nothing focused ${where()}")
        val focused = focusedNodes()
        focused.forEach { node ->
            val bounds = node.boundsInRoot
            if (bounds.width <= 0f || bounds.height <= 0f) fail("focused node not placed ($bounds) ${where()}")
        }
        if (focused.isEmpty()) {
            key(Key.DirectionDown)
            settle()
            if (focusedNodes().isEmpty()) fail("the D-pad finds no target ${where()}")
        }
    }

    /** Signed in: the active account changes outside the picker as well (Home reloads its feed). */
    private fun ComposeUiTest.switchAccount(auth: SwitchingAuth, random: Random, trace: MutableList<String>) {
        val next = listOf(AnnaAccount, BorisAccount, null)[random.nextInt(ACCOUNT_CHOICES)]
        trace += "account=${next?.displayName}"
        auth.activeAccount.value = next
        waitForIdle()
    }

    private fun ComposeUiTest.mutateRow(random: Random, trace: MutableList<String>) {
        val current = (rows.state.value as? ContinueWatchingState.Ready)?.items.orEmpty()
        val next = when (random.nextInt(ROW_CHANGES)) {
            0 -> current.drop(1)
            1 -> current.shuffled(random)
            2 -> emptyList()
            else -> (1..random.nextInt(1, MAX_ROW)).map(::item)
        }
        trace += "row=${next.map { it.video.title.removePrefix("Unfinished ") }}"
        rows.state.value = ContinueWatchingState.Ready(null, next)
        waitForIdle()
    }

    @Suppress("MagicNumber") // Action weights out of 100.
    private fun ComposeUiTest.fuzz(seed: Int, auth: SwitchingAuth? = null) {
        val random = Random(seed)
        val trace = mutableListOf("seed=$seed")
        repeat(STEPS_PER_SEED) {
            val action = random.nextInt(100)
            val key = when {
                action < 20 -> Key.DirectionDown
                action < 40 -> Key.DirectionUp
                action < 55 -> Key.DirectionLeft
                action < 72 -> Key.DirectionRight
                action < 78 -> Key.Back
                action < 82 -> Key.DirectionCenter
                action < 85 -> Key.Menu
                else -> null
            }
            when {
                key != null -> {
                    trace += key.toString()
                    key(key)
                }
                action < 90 -> {
                    trace += "long OK"
                    key(Key.DirectionCenter, long = true)
                }
                auth != null && action < 94 -> switchAccount(auth, random, trace)
                else -> mutateRow(random, trace)
            }
            assertFocusAlive(trace)
        }
    }

    /** AC-27: seeded random sequences on Home (drawer, rows, item menu, player and back, row changes). */
    @Test
    fun ac27RandomInputNeverLeavesTheDpadWithoutATarget() = runDesktopComposeUiTest(1280, 720) {
        launch()
        for (seed in 1..SEEDS) fuzz(seed)
    }

    /** AC-27 signed in: the drawer's account entry and its picker (a modal layer), account switches. */
    @Test
    fun ac27SignedInRandomInputNeverLeavesTheDpadWithoutATarget() = runDesktopComposeUiTest(1280, 720) {
        val auth = SwitchingAuth()
        launch(auth)
        for (seed in 1..SEEDS) fuzz(seed + SEEDS, auth)
    }

    private companion object {
        const val ACCOUNT_CHOICES = 3
        const val SEEDS = 6
        const val STEPS_PER_SEED = 60
        const val ROW_CHANGES = 4
        const val MAX_ROW = 6
        const val TraceTail = 14
        const val SettleFrames = 3
        const val LongPressMillis = 1_000L
    }
}
