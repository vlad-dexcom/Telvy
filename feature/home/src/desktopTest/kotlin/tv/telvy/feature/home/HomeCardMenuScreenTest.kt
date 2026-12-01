package tv.telvy.feature.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.LogSink
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.core.ui.component.LocalModalOpen
import tv.telvy.core.ui.component.ModalStack
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.ContinueWatchingItem
import tv.telvy.data.youtube.api.ContinueWatchingState
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.FeedSection
import tv.telvy.data.youtube.api.HistoryRemoval
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.TrendingCategory.Live
import tv.telvy.data.youtube.api.TrendingCategory.Music
import tv.telvy.data.youtube.api.WatchProgress
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import tv.telvy.data.youtube.testing.FakeContinueWatchingSource
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** video-card-menu AC-8, AC-12, AC-13, AC-14, AC-15, AC-17, AC-18, AC-19 on Home (§3.3, §3.4). */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
@Suppress("TooManyFunctions")
class HomeCardMenuScreenTest {
    private val previous = Locale.getDefault()
    private val source = TrendingSource().apply {
        first[Live] = page(1..5, "l")
        first[Music] = page(1..5, "m")
    }
    private val rows = FakeContinueWatchingSource()
    private val auth = TestAuthRepository(accounts = listOf(accountA))
    private val youtube = FakeAuthenticatedYouTube().apply {
        homeFeedResults = mapOf(
            HomeTopic.ForYou to feed(
                FeedSection(
                    "Recommended",
                    listOf(
                        entry(1, "r"),
                        FeedEntry(ContentItem.ChannelItem(fixtureChannel, null, null), null),
                        FeedEntry(ContentItem.PlaylistItem(fixturePlaylist), null),
                        entry(2, "r"),
                    ),
                    null,
                ),
            ),
        )
    }
    private val opened = mutableListOf<VideoId>()
    private val channels = mutableListOf<ChannelId>()
    private val stack = ModalStack()
    private val logs = RecordingLogSink()
    private var previousSink: LogSink = Log.sink
    private var previousLevel = Log.minLevel

    @BeforeTest
    fun setUp() {
        Locale.setDefault(Locale.ENGLISH)
        previousSink = Log.sink
        previousLevel = Log.minLevel
        Log.sink = logs
        Log.minLevel = LogLevel.Verbose
    }

    @AfterTest
    fun tearDown() {
        Locale.setDefault(previous)
        Log.sink = previousSink
        Log.minLevel = previousLevel
    }

    private fun item(n: Int) =
        ContinueWatchingItem(video(n, "cw"), WatchProgress(0.5f, 120.seconds), HistoryRemoval("t$n"))

    private fun ComposeUiTest.home(device: DeviceType = DeviceType.Tv, width: Int = 1920, height: Int = 1080) {
        val viewModel = HomeViewModel(source, { auth }, { youtube }, { rows }, fallbackQuery = { null })
        setContent {
            Box(Modifier.requiredSize(width.dp, height.dp)) {
                CompositionLocalProvider(LocalModalOpen provides stack) {
                    TelvyRoot(deviceType = device) {
                        HomeScreen(
                            viewModel,
                            onOpenVideo = { opened += it },
                            onOpenChannel = { channels += it },
                            onOpenPlaylist = {},
                            onSignIn = {},
                        )
                    }
                }
            }
        }
        waitUntil(timeoutMillis = 5_000) { exists(HomeTags.LIST) }
        waitForIdle()
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.holdOk() {
        onRoot().performKeyPress(KeyEvent(Key.DirectionCenter, KeyEventType.KeyDown))
        mainClock.advanceTimeBy(LongPress)
        onRoot().performKeyPress(KeyEvent(Key.DirectionCenter, KeyEventType.KeyUp))
        waitForIdle()
    }

    private val focusable = SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused)

    /** The menu entries, in order (buttons of the open sheet). */
    private fun ComposeUiTest.entries(): List<String> = listOf("Go to channel", "Remove from watch history")
        .filter { onAllNodes(hasText(it) and focusable).fetchSemanticsNodes().isNotEmpty() }

    private fun ComposeUiTest.entriesInOrder(): List<String> = entries().sortedBy { label ->
        onNode(hasText(label) and focusable).fetchSemanticsNode().boundsInRoot.top
    }

    private fun ComposeUiTest.focus(tag: String) {
        onNodeWithTag(tag).performSemanticsAction(SemanticsActions.RequestFocus)
        waitForIdle()
    }

    /** AC-8: guest feed cards and Continue watching cards; entries and focus; short OK and the Menu key. */
    @Test
    fun ac8TvGuestFeedAndContinueWatching() = runDesktopComposeUiTest(1920, 1080) {
        rows.state.value = ContinueWatchingState.Ready(null, listOf(item(1), item(2)))
        home()
        waitUntil { exists(HomeTags.continueWatchingCard(video(1, "cw").id)) }
        focus(HomeTags.continueWatchingCard(video(1, "cw").id))
        holdOk()
        assertEquals(listOf("Go to channel", "Remove from watch history"), entriesInOrder())
        onNode(hasText("Go to channel") and focusable).assertIsFocused()
        press(Key.Back)

        val feed = HomeTags.card(video(2, "m").id)
        focus(feed)
        holdOk()
        assertEquals(listOf("Go to channel"), entries())
        onNode(hasText("Go to channel") and focusable).assertIsFocused()
        assertTrue(opened.isEmpty(), "a held OK does not navigate")
        // AC-15: Back returns focus to the invoking card.
        press(Key.Back)
        assertEquals(emptyList(), entries())
        onNodeWithTag(feed).assertIsFocused()
        press(Key.Menu)
        assertEquals(listOf("Go to channel"), entries())
        press(Key.Back)
        press(Key.DirectionCenter)
        assertEquals(listOf(video(2, "m").id), opened)
    }

    /** AC-8: personal rows: video entries have the menu, channel and playlist cards do not. */
    @Test
    fun ac8TvPersonalVideoEntriesOnly() = runDesktopComposeUiTest(1920, 1080) {
        auth.activeAccount.value = accountA
        rows.state.value = ContinueWatchingState.Ready(accountA.id, emptyList())
        home()
        waitUntil { exists(HomeTags.card(video(1, "r").id)) }
        focus(HomeTags.card(video(1, "r").id))
        holdOk()
        assertEquals(listOf("Go to channel"), entries())
        press(Key.Back)
        listOf(HomeTags.channelCard(fixtureChannel.id), HomeTags.playlistCard(fixturePlaylist.id)).forEach { tag ->
            val config = onNodeWithTag(tag).fetchSemanticsNode().config
            val actions = config.getOrElseNullable(SemanticsActions.CustomActions) { null }.orEmpty()
            assertTrue(actions.none { it.label == "Go to channel" }, tag)
        }
    }

    /** AC-14 (Home, known ID): Go to channel closes the menu and opens that channel once. */
    @Test
    fun ac14GoToChannelOpensOnce() = runDesktopComposeUiTest(1920, 1080) {
        rows.state.value = ContinueWatchingState.Ready(null, emptyList())
        home()
        val feed = HomeTags.card(video(3, "l").id)
        waitUntil { exists(feed) }
        focus(feed)
        holdOk()
        press(Key.DirectionCenter)
        waitUntil { channels.isNotEmpty() }
        waitForIdle()
        assertEquals(listOf(video(3, "l").channel.id!!), channels)
        assertEquals(emptyList(), entries())
        assertFalse(stack.isOpen)
    }

    /** AC-12 (Phone): a long tap opens the sheet with Go to channel; a tap opens the video. */
    @Test
    fun ac12PhoneLongTap() = runDesktopComposeUiTest(360, 640) {
        rows.state.value = ContinueWatchingState.Ready(null, emptyList())
        home(DeviceType.Phone, 360, 640)
        val feed = HomeTags.card(video(1, "l").id)
        waitUntil { exists(feed) }
        onNodeWithTag(feed).performTouchInput { longClick() }
        waitForIdle()
        assertEquals(listOf("Go to channel"), entries())
        assertTrue(opened.isEmpty())
        press(Key.Back)
        onNodeWithTag(feed).performTouchInput { click() }
        waitForIdle()
        assertEquals(listOf(video(1, "l").id), opened)
    }

    /** AC-13 (Desktop): right-click and Shift+F10 open the menu; a click opens the video. */
    @Test
    fun ac13DesktopPointerAndKeyboard() = runDesktopComposeUiTest(1280, 800) {
        rows.state.value = ContinueWatchingState.Ready(null, emptyList())
        home(DeviceType.Desktop, 1280, 800)
        val feed = HomeTags.card(video(1, "l").id)
        waitUntil { exists(feed) }
        onNodeWithTag(feed).performMouseInput { rightClick() }
        waitForIdle()
        assertEquals(listOf("Go to channel"), entries())
        press(Key.Escape)
        onNodeWithTag(feed).assertIsFocused()
        onRoot().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F10) } }
        waitForIdle()
        assertEquals(listOf("Go to channel"), entries())
        press(Key.Escape)
        onNodeWithTag(feed).performMouseInput { click() }
        waitForIdle()
        assertEquals(listOf(video(1, "l").id), opened)
    }

    /** AC-17: the feed card's custom actions; AC-18: the Russian label. */
    @Test
    fun ac17AccessibilityAndAc18Russian() = runDesktopComposeUiTest(1920, 1080) {
        Locale.setDefault(Locale.forLanguageTag("ru"))
        rows.state.value = ContinueWatchingState.Ready(null, emptyList())
        home()
        val feed = HomeTags.card(video(1, "l").id)
        waitUntil { exists(feed) }
        val actions = onNodeWithTag(feed).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Другие действия", "Перейти на канал"), actions.map { it.label })
        focus(feed)
        holdOk()
        onNode(hasText("Перейти на канал") and focusable).assertIsFocused()
        press(Key.Back)
        runOnIdle { actions.last().action() }
        waitUntil { channels.isNotEmpty() }
        assertEquals(listOf(video(1, "l").channel.id!!), channels)
        // AC-19: nothing identifying in the logs.
        val logged = logs.entries.joinToString { it.message }
        listOf(video(1, "l").id.value, video(1, "l").title).forEach { assertFalse(logged.contains(it)) }
    }

    private companion object {
        const val LongPress = 1_000L
    }
}
