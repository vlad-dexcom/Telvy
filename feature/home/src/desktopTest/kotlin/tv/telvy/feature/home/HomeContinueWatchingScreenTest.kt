package tv.telvy.feature.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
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
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.LogSink
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.core.ui.component.LocalModalOpen
import tv.telvy.core.ui.component.ModalStack
import tv.telvy.data.youtube.api.ContinueWatchingItem
import tv.telvy.data.youtube.api.ContinueWatchingState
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

/** continue-watching PR-C2: the Continue watching row, item menu and removal dialog on Home (AC-14, AC-16…AC-28). */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
@Suppress("TooManyFunctions", "LargeClass") // One test per acceptance-criterion aspect, plus helpers.
class HomeContinueWatchingScreenTest {
    private val previous = Locale.getDefault()
    private val source = TrendingSource().apply {
        first[Live] = page(1..5, "l")
        first[Music] = page(1..5, "m")
    }
    private val rows = FakeContinueWatchingSource()
    private val auth = TestAuthRepository(accounts = listOf(accountA, accountB))
    private val youtube = FakeAuthenticatedYouTube().apply {
        homeFeedResults = mapOf(HomeTopic.ForYou to feed(shelf("Recommended", 1..4, "r")))
    }
    private val opened = mutableListOf<VideoId>()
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

    private fun item(n: Int) = ContinueWatchingItem(
        video = video(n, "cw"),
        progress = WatchProgress(0.5f, 120.seconds),
        removal = HistoryRemoval("$SecretToken-$n"),
    )

    private fun ready(account: String?, range: IntRange) = ContinueWatchingState.Ready(account, range.map(::item))

    private fun ComposeUiTest.home(
        deviceType: DeviceType = DeviceType.Tv,
        width: Int = 1920,
        height: Int = 1080,
        await: String? = cwTag(1),
    ) {
        val viewModel = HomeViewModel(
            source,
            auth = { auth },
            youtube = { youtube },
            continueWatching = { rows },
            fallbackQuery = { null },
        )
        setContent {
            Box(Modifier.requiredSize(width.dp, height.dp)) {
                CompositionLocalProvider(LocalModalOpen provides stack) {
                    TelvyRoot(deviceType = deviceType) {
                        HomeScreen(
                            viewModel,
                            onOpenVideo = { opened += it },
                            onOpenChannel = {},
                            onOpenPlaylist = {},
                            onSignIn = {},
                        )
                    }
                }
            }
        }
        if (await != null) waitUntil(timeoutMillis = HangGuard) { exists(await) }
        waitForIdle()
    }

    private fun cwTag(n: Int) = HomeTags.continueWatchingCard(video(n, "cw").id)

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.cw(n: Int) = onNodeWithTag(cwTag(n))

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    /** OK held past the long-press timeout: KeyDown, its auto-repeats, then the KeyUp. */
    private fun ComposeUiTest.holdOk(key: Key = Key.DirectionCenter) {
        onRoot().performKeyPress(KeyEvent(key, KeyEventType.KeyDown))
        mainClock.advanceTimeBy(LongPress)
        repeat(3) {
            onRoot().performKeyPress(KeyEvent(key, KeyEventType.KeyDown))
            mainClock.advanceTimeBy(50)
        }
        onRoot().performKeyPress(KeyEvent(key, KeyEventType.KeyUp))
        waitForIdle()
    }

    private val menuEntry = hasText("Remove from watch history")

    private val isFocusable = SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused)

    private fun ComposeUiTest.menuOpen() = onAllNodes(menuEntry).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.dialogOpen() = exists(HomeTags.REMOVAL_DIALOG)

    /** Menu → Remove → dialog, then waits out the confirm guard. */
    private fun ComposeUiTest.openDialogFor(n: Int) {
        cw(n).performSemanticsAction(SemanticsActions.OnLongClick)
        waitForIdle()
        onNode(menuEntry).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil(timeoutMillis = HangGuard) { dialogOpen() }
        mainClock.advanceTimeBy(ConfirmGuard.inWholeMilliseconds + 100)
        waitForIdle()
    }

    private fun ComposeUiTest.top(tag: String): Float = onNodeWithTag(tag).getBoundsInRoot().top.value

    // AC-16

    /** AC-16 (TV, guest): the titled row is the first row, its cards show the progress bar; Up goes nowhere. */
    @Test
    fun ac16TvGuestRowIsFirstWithProgress() = runDesktopComposeUiTest(1920, 1080) {
        rows.state.value = ready(null, 1..4)
        home()
        onNode(hasText("Continue watching") and hasAnyAncestor(hasTestTag(HomeTags.CONTINUE_WATCHING))).assertExists()
        assertTrue(top(HomeTags.CONTINUE_WATCHING) < top(HomeTags.row(Live)))
        onNode(hasTestTag("video_card_progress") and hasAnyAncestor(hasTestTag(cwTag(1))), useUnmergedTree = true)
            .assertExists()
        // AC-22: initial focus on the row's first card; Up (guest) stays; Down → the first card of the next row.
        cw(1).assertIsFocused()
        press(Key.DirectionUp)
        cw(1).assertIsFocused()
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        press(Key.DirectionDown)
        onNodeWithTag(HomeTags.card(video(1, "l").id)).assertIsFocused()
        press(Key.DirectionUp)
        onNode(isFocused() and hasAnyAncestor(hasTestTag(HomeTags.CONTINUE_WATCHING))).assertExists()
    }

    /** AC-16: without items there is no row node and no gap (the first trending row starts the list). */
    @Test
    fun ac16NoItemsNoRow() = runDesktopComposeUiTest(1920, 1080) {
        rows.state.value = ready(null, IntRange.EMPTY)
        home(await = HomeTags.card(video(1, "l").id))
        onNodeWithTag(HomeTags.CONTINUE_WATCHING).assertDoesNotExist()
        // The first row directly at the top of the list content (its 27dp safe-area contentPadding on TV).
        assertEquals(top(HomeTags.LIST) + 27f, top(HomeTags.row(Live)), 1f)
        onNodeWithTag(HomeTags.card(video(1, "l").id)).assertIsFocused()
    }

    /** AC-16 (TV): personal → chips, row, feed rows; Up from the row → the chips. */
    @Test
    fun ac16PersonalOrder() = runDesktopComposeUiTest(1920, 1080) {
        auth.activeAccount.value = accountA
        rows.state.value = ready(accountA.id, 1..3)
        home()
        assertTrue(top(HomeTags.CHIPS) < top(HomeTags.CONTINUE_WATCHING))
        assertTrue(top(HomeTags.CONTINUE_WATCHING) < top(HomeTags.card(video(1, "r").id)))
        cw(1).assertIsFocused()
        press(Key.DirectionUp)
        onNode(isFocused() and hasAnyAncestor(hasTestTag(HomeTags.CHIPS))).assertExists()
    }

    /** AC-16 (TV): fallback → notice, row, trending rows; Up from the row → the notice action. */
    @Test
    fun ac16FallbackOrder() = runDesktopComposeUiTest(1920, 1080) {
        auth.activeAccount.value = accountA
        youtube.homeFeedResults = mapOf(HomeTopic.ForYou to failure(AppError.Network("offline")))
        rows.state.value = ready(accountA.id, 1..3)
        home()
        assertTrue(top(HomeTags.NOTICE) < top(HomeTags.CONTINUE_WATCHING))
        assertTrue(top(HomeTags.CONTINUE_WATCHING) < top(HomeTags.row(Live)))
        cw(1).assertIsFocused()
        press(Key.DirectionUp)
        onNodeWithTag(HomeTags.NOTICE_ACTION).assertIsFocused()
    }

    /** AC-16 (Phone, Desktop): the row is above the trending rows. */
    @Test
    fun ac16PhoneAndDesktopLayout() {
        listOf(DeviceType.Phone to (360 to 640), DeviceType.Desktop to (1280 to 800)).forEach { (device, size) ->
            runDesktopComposeUiTest(size.first, size.second) {
                rows.state.value = ready(null, 1..3)
                home(device, size.first, size.second)
                assertTrue(top(HomeTags.CONTINUE_WATCHING) < top(HomeTags.row(Live)), "$device")
            }
        }
    }

    // AC-17 … AC-19

    /**
     * AC-17 (TV): a held OK opens the menu without navigating; its KeyUp activates nothing. Focus is on Go to channel,
     * Remove is last, and feed cards open a menu too (superseded by video-card-menu AC-8).
     */
    @Test
    fun ac17TvLongPressOpensMenu() = runDesktopComposeUiTest(1920, 1080) {
        rows.state.value = ready(null, 1..3)
        home()
        holdOk()
        assertTrue(menuOpen())
        onNode(hasText("Go to channel") and isFocusable).assertIsFocused()
        press(Key.DirectionDown)
        onNode(menuEntry).assertIsFocused()
        assertEquals(emptyList(), opened)
        assertFalse(dialogOpen())
        assertTrue(stack.isOpen)

        // AC-21: Back closes the menu and focus returns to the invoking card.
        press(Key.Back)
        assertFalse(menuOpen())
        cw(1).assertIsFocused()

        // A short OK opens the player (AC-51); the Menu key opens the menu.
        press(Key.DirectionCenter)
        assertEquals(listOf(video(1, "cw").id), opened)
        press(Key.Menu)
        assertTrue(menuOpen())
        press(Key.Back)

        // Feed cards open a menu with Go to channel only (video-card-menu AC-8); a held OK is not their click.
        press(Key.DirectionDown)
        onNodeWithTag(HomeTags.card(video(1, "l").id)).assertIsFocused()
        holdOk()
        assertFalse(menuOpen())
        onNode(hasText("Go to channel") and isFocusable).assertIsFocused()
        assertEquals(video(1, "cw").id, opened.last())
    }

    /** AC-18 (Phone): a long tap opens the menu as a bottom sheet without navigating; a tap opens the video. */
    @Test
    fun ac18PhoneLongTap() = runDesktopComposeUiTest(360, 640) {
        rows.state.value = ready(null, 1..3)
        home(DeviceType.Phone, 360, 640)
        cw(1).performTouchInput { longClick() }
        waitForIdle()
        assertTrue(menuOpen())
        assertEquals(emptyList(), opened)
        val entry = onNode(menuEntry).getBoundsInRoot()
        assertTrue(entry.bottom.value > 640 / 2, "bottom sheet")
        stack.handleBack()
        waitForIdle()
        assertFalse(menuOpen())
        cw(1).performTouchInput { click() }
        waitForIdle()
        assertEquals(listOf(video(1, "cw").id), opened)
    }

    /** AC-19 (Desktop): right-click, a mouse long press and Shift+F10 open the menu; a click opens the video. */
    @Test
    fun ac19DesktopPointerAndKeyboard() = runDesktopComposeUiTest(1280, 800) {
        rows.state.value = ready(null, 1..3)
        home(DeviceType.Desktop, 1280, 800)
        cw(2).performMouseInput { rightClick() }
        waitForIdle()
        assertTrue(menuOpen())
        press(Key.Escape)
        assertFalse(menuOpen())

        cw(2).performMouseInput {
            press()
            advanceEventTime(LongPress)
        }
        mainClock.advanceTimeBy(LongPress)
        cw(2).performMouseInput { release() }
        waitForIdle()
        assertTrue(menuOpen())
        press(Key.Escape)
        assertEquals(emptyList(), opened)

        // Focus came back to the invoking card (AC-21 rule on Desktop with keyboard focus).
        cw(2).assertIsFocused()
        onRoot().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F10) } }
        waitForIdle()
        assertTrue(menuOpen())
        press(Key.Escape)

        cw(3).performMouseInput { click() }
        waitForIdle()
        assertEquals(listOf(video(3, "cw").id), opened)
    }

    // AC-20

    /** AC-20: the dialog, its guard, Cancel/Back without a call, Remove once, in progress, failure with Retry. */
    @Test
    fun ac20ConfirmDialog() = runDesktopComposeUiTest(1920, 1080) {
        rows.state.value = ready(null, 1..3)
        home()
        holdOk()
        press(Key.DirectionDown)
        press(Key.DirectionCenter)
        waitUntil(timeoutMillis = HangGuard) { dialogOpen() }
        assertFalse(menuOpen())
        onNode(hasText("Remove from watch history?")).assertExists()
        onNode(hasText("\"${video(1, "cw").title}\" will be removed from the watch history on this device."))
            .assertExists()
        onNodeWithTag(HomeTags.REMOVAL_CANCEL).assertIsFocused()
        // Within ConfirmGuard the confirm button is disabled: focus cannot reach it and it cannot be clicked.
        onNodeWithTag(HomeTags.REMOVAL_CONFIRM).assertIsNotEnabled()
        press(Key.DirectionRight)
        onNodeWithTag(HomeTags.REMOVAL_CANCEL).assertIsFocused()
        assertTrue(rows.removals.isEmpty())
        mainClock.advanceTimeBy(ConfirmGuard.inWholeMilliseconds)
        waitForIdle()
        onNodeWithTag(HomeTags.REMOVAL_CONFIRM).assertIsEnabled()
        press(Key.DirectionRight)
        onNodeWithTag(HomeTags.REMOVAL_CONFIRM).assertIsFocused()
        press(Key.DirectionLeft)

        // Cancel and Back close without a call; focus returns to the invoking card (AC-21).
        onNodeWithTag(HomeTags.REMOVAL_CANCEL).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil(timeoutMillis = HangGuard) { !dialogOpen() }
        waitForIdle()
        cw(1).assertIsFocused()
        openDialogFor(1)
        press(Key.Back)
        waitUntil(timeoutMillis = HangGuard) { !dialogOpen() }
        waitForIdle()
        assertTrue(rows.removals.isEmpty())
        cw(1).assertIsFocused()

        // In progress: both buttons disabled, "Removing…", Back does nothing; then a failure shows the error.
        val gate = CompletableDeferred<Unit>()
        rows.removeGate = gate
        rows.removeResult = AppResult.Failure(AppError.Network("offline"))
        openDialogFor(1)
        onNodeWithTag(HomeTags.REMOVAL_CONFIRM).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil(timeoutMillis = HangGuard) { rows.removals.size == 1 }
        waitUntil(timeoutMillis = HangGuard) { onAllNodes(hasText("Removing…")).fetchSemanticsNodes().isNotEmpty() }
        onNode(hasText("Removing…")).assertExists()
        onNodeWithTag(HomeTags.REMOVAL_CONFIRM).assertIsNotEnabled()
        onNodeWithTag(HomeTags.REMOVAL_CANCEL).assertIsNotEnabled()
        stack.handleBack()
        waitForIdle()
        assertTrue(dialogOpen())
        gate.complete(Unit)
        waitUntil(timeoutMillis = HangGuard) { exists(HomeTags.REMOVAL_ERROR) }
        val notice = onNodeWithTag(HomeTags.REMOVAL_ERROR).fetchSemanticsNode()
        assertTrue(notice.config.getOrNull(SemanticsProperties.LiveRegion) != null)
        onNode(hasText("Retry") and hasAnyAncestor(hasTestTag(HomeTags.REMOVAL_CONFIRM)), useUnmergedTree = true)
            .assertExists()
        assertTrue(exists(cwTag(1)))
    }

    /** AC-20: the signed-in body names the account's YouTube history; Remove calls remove(account, item) once. */
    @Test
    fun ac20AccountBodyAndRemove() = runDesktopComposeUiTest(1920, 1080) {
        auth.activeAccount.value = accountA
        rows.state.value = ready(accountA.id, 1..2)
        home()
        openDialogFor(2)
        onNode(
            hasText("\"${video(2, "cw").title}\" will be removed from your YouTube watch history on all your devices."),
        ).assertExists()
        onNodeWithTag(HomeTags.REMOVAL_CONFIRM).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil(timeoutMillis = HangGuard) { !dialogOpen() }
        waitForIdle()
        assertEquals(listOf(accountA.id to item(2)), rows.removals)
        assertFalse(exists(cwTag(2)))
    }

    /** §4.3 "long titles ellipsize": the menu title keeps two lines, the dialog body a shortened title. */
    @Test
    fun ac20LongTitlesEllipsize() = runDesktopComposeUiTest(1920, 1080) {
        val long = "Very long title of a video ".repeat(12).trim()
        val titled = item(1).let { it.copy(video = it.video.copy(title = long)) }
        rows.state.value = ContinueWatchingState.Ready(null, listOf(titled))
        home()
        cw(1).performSemanticsAction(SemanticsActions.OnLongClick)
        waitForIdle()
        val layouts = mutableListOf<TextLayoutResult>()
        onNode(hasText(long) and !hasAnyAncestor(hasTestTag(cwTag(1))), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue(layouts.single().lineCount <= 2 && layouts.single().hasVisualOverflow)
        onNode(menuEntry).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil(timeoutMillis = HangGuard) { dialogOpen() }
        val body = "\"${long.ellipsized(80)}\" will be removed from the watch history on this device."
        onNode(hasText(body)).assertExists()
        assertTrue(long.ellipsized(80).length == 80 && long.ellipsized(80).endsWith("…"))
    }

    // AC-21

    /** AC-21 (TV): after removal focus goes to the card now at that index, else the new last card. */
    @Test
    fun ac21FocusAfterRemovalInTheRow() = runDesktopComposeUiTest(1920, 1080) {
        rows.state.value = ready(null, 1..4)
        home()
        press(Key.DirectionRight)
        cw(2).assertIsFocused()
        removeFocused()
        cw(3).assertIsFocused()
        press(Key.DirectionRight)
        cw(4).assertIsFocused()
        removeFocused()
        cw(3).assertIsFocused()
    }

    /** AC-21 (TV): removing the only card hides the row and focuses the first card of the next row. */
    @Test
    fun ac21FocusAfterTheRowIsGone() = runDesktopComposeUiTest(1920, 1080) {
        rows.state.value = ready(null, 1..1)
        home()
        removeFocused()
        onNodeWithTag(HomeTags.CONTINUE_WATCHING).assertDoesNotExist()
        onNodeWithTag(HomeTags.card(video(1, "l").id)).assertIsFocused()
    }

    /** AC-21 (TV): with no feed row below, removing the only card focuses Refresh (the empty Home's action). */
    @Test
    fun ac21FocusRefreshWithoutFeedRows() = runDesktopComposeUiTest(1920, 1080) {
        source.first.clear()
        rows.state.value = ready(null, 1..1)
        home()
        removeFocused()
        onNode(isFocused() and hasAnyAncestor(hasTestTag(HomeTags.EMPTY)) and hasText("Refresh")).assertExists()
    }

    private fun ComposeUiTest.removeFocused() {
        holdOk()
        press(Key.DirectionDown)
        press(Key.DirectionCenter)
        mainClock.advanceTimeBy(ConfirmGuard.inWholeMilliseconds + 100)
        waitForIdle()
        onNodeWithTag(HomeTags.REMOVAL_CONFIRM).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil(timeoutMillis = HangGuard) { !dialogOpen() }
        mainClock.advanceTimeBy(200)
        waitForIdle()
    }

    // AC-22

    /** AC-22: a row arriving within RowSettleWait after the feed takes the initial focus. */
    @Test
    fun ac22RowWithinSettleWaitTakesInitialFocus() = runDesktopComposeUiTest(1920, 1080) {
        rows.state.value = ContinueWatchingState.Loading
        home(await = HomeTags.card(video(1, "l").id))
        onNodeWithTag(HomeTags.card(video(1, "l").id)).fetchSemanticsNode().let { node ->
            assertTrue(node.config.getOrNull(SemanticsProperties.Focused) != true)
        }
        rows.state.value = ready(null, 1..2)
        waitUntil(timeoutMillis = HangGuard) { exists(cwTag(1)) }
        waitForIdle()
        cw(1).assertIsFocused()
    }

    /** AC-22: a row arriving later never moves focus, and the list stays at its top showing it. */
    @Test
    fun ac22LateRowKeepsFocusAndScrollsToTop() = runDesktopComposeUiTest(1920, 1080) {
        rows.state.value = ContinueWatchingState.Loading
        home(await = HomeTags.card(video(1, "l").id))
        mainClock.advanceTimeBy(RowSettleWait.inWholeMilliseconds + 200)
        waitForIdle()
        onNodeWithTag(HomeTags.card(video(1, "l").id)).assertIsFocused()
        rows.state.value = ready(null, 1..2)
        waitUntil(timeoutMillis = HangGuard) { exists(cwTag(1)) }
        waitForIdle()
        onNodeWithTag(HomeTags.card(video(1, "l").id)).assertIsFocused()
        assertTrue(top(HomeTags.CONTINUE_WATCHING) >= top(HomeTags.LIST))
    }

    // AC-14 (UI), AC-24, AC-27, AC-28

    /** AC-14 (UI): an open item menu closes on an identity switch. */
    @Test
    fun ac14MenuClosesOnIdentitySwitch() = runDesktopComposeUiTest(1920, 1080) {
        auth.activeAccount.value = accountA
        rows.state.value = ready(accountA.id, 1..2)
        home()
        holdOk()
        assertTrue(menuOpen())
        auth.activeAccount.value = accountB
        waitUntil(timeoutMillis = HangGuard) { !menuOpen() }
        assertFalse(stack.isOpen)
    }

    /**
     * AC-24: each card has the "Remove from watch history" custom action (last, after Go to channel, video-card-menu
     * AC-17); it opens the dialog (paneTitle).
     */
    @Test
    fun ac24AccessibilityCustomAction() = runDesktopComposeUiTest(1920, 1080) {
        rows.state.value = ready(null, 1..2)
        home()
        val actions = cw(2).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("More options", "Go to channel", "Remove from watch history"), actions.map { it.label })
        actions.last().action()
        waitForIdle()
        assertTrue(dialogOpen())
        val pane = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Remove from watch history?")
        onNode(pane).assertExists()
    }

    /** AC-27 / AC-28: modal layers are on the stack; one platform Back closes one layer; no private data in logs. */
    @Test
    fun ac28ModalStackAndOneBackPerLayer() = runDesktopComposeUiTest(1920, 1080) {
        rows.state.value = ready(null, 1..2)
        home()
        holdOk()
        assertEquals(1, stack.count)
        onNode(menuEntry).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertEquals(1, stack.count)
        assertTrue(dialogOpen())
        mainClock.advanceTimeBy(ConfirmGuard.inWholeMilliseconds)
        assertTrue(stack.handleBack())
        waitUntil(timeoutMillis = HangGuard) { !stack.isOpen }
        assertFalse(stack.handleBack())
        val private = listOf(SecretToken, video(1, "cw").title, video(1, "cw").id.value)
        logs.entries.forEach { entry -> private.forEach { assertFalse(it in entry.message, entry.message) } }
    }

    private companion object {
        const val LongPress = 600L

        /**
         * HomeViewModel runs on the real Main (Swing) dispatcher, not on the test clock, so these waits take wall time
         * that grows with host load (cold JVM, parallel Gradle workers). Only a hang guard, not a speed budget.
         */
        const val HangGuard = 60_000L
    }
}
