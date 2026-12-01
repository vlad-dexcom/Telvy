package tv.telvy.core.ui.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.ui.VideoCard
import tv.telvy.core.ui.press
import tv.telvy.core.ui.restyleVideo
import tv.telvy.core.ui.screen
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * video-card-menu AC-14…AC-17 on the shared card menu ([videoCardMenu], [VideoCardMenuOverlay], [ChannelLookup]) that
 * Home, Search, Playlist and Library use: navigation once per selection, the busy entry, failure and retry, Back
 * while busy, focus return and the accessibility actions. The screens' own tests cover their wiring.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion, plus helpers.
class VideoCardMenuTest {
    private val channel = ChannelId("UC" + "k".repeat(22))
    private val known = restyleVideo(1)
    private val idless = restyleVideo(2).copy(channel = ChannelRef(null, "Blender"))
    private val third = restyleVideo(3).copy(channel = ChannelRef(null, "Blender"))

    /** Gated `details`: each call waits for [gate] (when set), then returns [result]. */
    private inner class Details {
        var calls = 0
        var cancelled = 0
        var gate: CompletableDeferred<Unit>? = null
        var result: AppResult<Video> = AppResult.Success(idless.copy(channel = ChannelRef(channel, "Blender")))

        suspend fun call(id: VideoId): AppResult<Video> {
            calls++
            try {
                gate?.await()
            } catch (e: CancellationException) {
                cancelled++
                throw e
            }
            return result.let { r -> if (r is AppResult.Success) AppResult.Success(r.value.copy(id = id)) else r }
        }
    }

    private class Host(scope: CoroutineScope, details: suspend (VideoId) -> AppResult<Video>) : ChannelMenuHost {
        val lookup = ChannelLookup(scope, details)

        override fun prepareChannel(video: Video) = lookup.prepare(video)

        override fun openChannel(video: Video) = lookup.open(video)

        override fun closeChannel() = lookup.close()

        override fun channelOpened() = lookup.opened()
    }

    private val opened = mutableListOf<ChannelId>()
    private var videos by mutableStateOf(listOf(known, idless, third))
    private lateinit var menu: CardMenu

    private fun ComposeUiTest.cards(details: Details, device: DeviceType = DeviceType.Tv) {
        screen(device, width = 1200.dp, height = 700.dp) {
            val scope = rememberCoroutineScope()
            val host = remember { Host(scope, details::call) }
            menu = remember { CardMenu() }
            val target by host.lookup.target.collectAsState()
            val toOpen by host.lookup.toOpen.collectAsState()
            Box(Modifier.fillMaxSize()) {
                Row {
                    videos.forEachIndexed { index, video ->
                        VideoCard(
                            video,
                            onClick = {},
                            modifier = Modifier.width(300.dp).testTag("card${video.id.value}")
                                .videoCardMenu(menu, host, "row", video, index),
                        )
                    }
                }
                val open = menu.open
                VideoCardMenuOverlay(
                    menu = menu,
                    video = open?.let { card -> videos.firstOrNull { it.id.value == card.video } },
                    target = target,
                    toOpen = toOpen,
                    host = host,
                    onOpenChannel = { opened += it },
                )
            }
        }
    }

    private fun ComposeUiTest.card(video: Video) = onNodeWithTag("card${video.id.value}")

    private fun ComposeUiTest.holdOk() {
        onRoot().performKeyPress(KeyEvent(Key.DirectionCenter, KeyEventType.KeyDown))
        mainClock.advanceTimeBy(LongPress)
        onRoot().performKeyPress(KeyEvent(Key.DirectionCenter, KeyEventType.KeyUp))
        waitForIdle()
    }

    private val focusable = SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused)

    private fun ComposeUiTest.entry(label: String) = onNode(hasText(label) and focusable)

    private fun ComposeUiTest.menuShown() = onAllNodes(hasText("Go to channel") and focusable)
        .fetchSemanticsNodes().isNotEmpty() || onAllNodes(hasText("Opening channel…") and focusable)
        .fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.focus(video: Video) {
        runOnIdle { card(video).fetchSemanticsNode() }
        card(video).performSemanticsAction(SemanticsActions.RequestFocus)
        waitForIdle()
    }

    /** AC-14 (known ID), AC-15: Back returns to the card; Go to channel navigates once, then focus is on the card. */
    @Test
    fun ac14KnownIdNavigatesOnceAndAc15BackReturnsFocus() = runComposeUiTest {
        val details = Details()
        cards(details)
        focus(known)
        holdOk()
        entry("Go to channel").assertIsFocused()
        press(Key.Back)
        assertFalse(menuShown())
        card(known).assertIsFocused()

        holdOk()
        press(Key.DirectionCenter)
        assertEquals(listOf(known.channel.id!!), opened)
        assertFalse(menuShown())
        card(known).assertIsFocused()
        assertEquals(0, details.calls)
    }

    /** AC-14 (ID-less, gated): busy "Opening channel…", presses ignored, the release navigates once. */
    @Test
    fun ac14IdLessBusyThenNavigates() = runComposeUiTest {
        val details = Details().apply { gate = CompletableDeferred() }
        cards(details)
        focus(idless)
        holdOk()
        assertEquals(1, details.calls, "the lookup starts when the menu opens")
        press(Key.DirectionCenter)
        entry("Opening channel…").assertIsFocused()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Loading"))
        press(Key.DirectionCenter)
        assertEquals(1, details.calls)
        assertTrue(opened.isEmpty())
        details.gate!!.complete(Unit)
        waitForIdle()
        assertEquals(listOf(channel), opened)
        assertFalse(menuShown())
        card(idless).assertIsFocused()
    }

    /** AC-14 (failure): the notice is shown, focus stays on the entry, pressing it retries. */
    @Test
    fun ac14FailureShowsNoticeAndRetries() = runComposeUiTest {
        val details = Details().apply { result = AppResult.Failure(AppError.Network("offline")) }
        cards(details)
        focus(idless)
        holdOk()
        assertEquals(1, details.calls)
        onNodeWithTag(ItemMenuTags.NOTICE).assertIsDisplayed()
        onNode(hasText("Couldn't open the channel. Check your connection and try again.")).assertExists()
        entry("Go to channel").assertIsFocused()
        details.result = AppResult.Success(idless.copy(channel = ChannelRef(channel, "Blender")))
        press(Key.DirectionCenter)
        assertEquals(2, details.calls)
        assertEquals(listOf(channel), opened)
    }

    /** AC-16: Back while busy closes the menu and cancels the lookup; no navigation afterwards. */
    @Test
    fun ac16BackWhileBusyCancels() = runComposeUiTest {
        val details = Details().apply { gate = CompletableDeferred() }
        cards(details)
        focus(idless)
        holdOk()
        press(Key.DirectionCenter)
        entry("Opening channel…").assertIsFocused()
        press(Key.Back)
        assertFalse(menuShown())
        assertEquals(1, details.cancelled)
        details.gate!!.complete(Unit)
        waitForIdle()
        assertTrue(opened.isEmpty())
        card(idless).assertIsFocused()
    }

    /** AC-15: the item leaves its container while the menu is open → it closes, focus goes to the same index. */
    @Test
    fun ac15ReloadClosesMenuAndFocusesSameIndex() = runComposeUiTest {
        cards(Details())
        focus(idless)
        holdOk()
        assertTrue(menuShown())
        videos = listOf(known, third)
        waitForIdle()
        assertFalse(menuShown())
        card(third).assertIsFocused()
    }

    /** AC-17: custom actions; "Go to channel" navigates (known ID) or opens the menu in the opening state. */
    @Test
    fun ac17AccessibilityActions() = runComposeUiTest {
        val details = Details().apply { gate = CompletableDeferred() }
        cards(details)
        val knownActions = card(known).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("More options", "Go to channel"), knownActions.map { it.label })
        runOnIdle { knownActions.last().action() }
        waitForIdle()
        assertEquals(listOf(known.channel.id!!), opened)
        assertFalse(menuShown())

        val actions = card(idless).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        runOnIdle { actions.last().action() }
        waitForIdle()
        entry("Opening channel…").assertExists()
        details.gate!!.complete(Unit)
        waitForIdle()
        assertEquals(listOf(known.channel.id!!, channel), opened)
    }

    private companion object {
        const val LongPress = 1_000L
    }
}
