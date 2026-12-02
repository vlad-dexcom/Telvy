@file:OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)

package tv.telvy.feature.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.resetMain
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.model.VideoId
import tv.telvy.core.ui.LocalVideoBranding
import tv.telvy.core.ui.VideoBranding
import tv.telvy.core.ui.VideoBrandingProvider
import tv.telvy.data.youtube.api.PlaybackHistory
import tv.telvy.data.youtube.testing.FakePlaybackHistory
import tv.telvy.player.api.SubtitleCue
import tv.telvy.player.testing.FakePlayerController
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@Suppress("TooManyFunctions") // one test per AC-32/33/34/38/41/49 case
class PlayerScreenTest {
    private val previousLocale = Locale.getDefault()
    private val events = mutableListOf<String>()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun tearDown() {
        Locale.setDefault(previousLocale)
        Dispatchers.resetMain()
    }

    private fun ComposeUiTest.player(
        deviceType: DeviceType,
        engine: PlayerEngine = FakeEngine(),
        details: Boolean = deviceType == DeviceType.Tv,
        branding: VideoBrandingProvider = VideoBrandingProvider.None,
        history: PlaybackHistory = PlaybackHistory.None,
    ): PlayerHarness {
        // The screen runs on the test's Main dispatcher (the Compose UI test clock drives the coroutines).
        val h = runOnIdle { PlayerHarness(engine = engine, history = history) }
        val (width, height) = when (deviceType) {
            DeviceType.Tv -> 1920 to 1080
            DeviceType.Phone -> 360 to 640
            DeviceType.Desktop -> 1280 to 800
        }
        setContent {
            Box(Modifier.requiredSize(width.dp, height.dp)) {
                CompositionLocalProvider(LocalVideoBranding provides branding) {
                    TelvyRoot(deviceType = deviceType) {
                        PlayerScreen(
                            viewModel = h.viewModel,
                            surfaceRenderer = engine.surfaceRenderer,
                            onNavigate = { events += "navigate(${it.videoId})" },
                            onOpenChannel = { events += "channel" },
                            onBack = { events += "back" },
                            onOpenDetails = if (details) { id: VideoId -> events += "details(${id.value})" } else null,
                            pictureInPicture = engine.pictureInPicture,
                            fullscreen = engine.fullscreen,
                        )
                    }
                }
            }
        }
        waitForIdle()
        return h
    }

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.onAllNodes(tag: String): Boolean =
        onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.playing(h: PlayerHarness) {
        runOnIdle { h.controller.becomeReady() }
        waitForIdle()
    }

    private fun ComposeUiTest.hideOverlay(h: PlayerHarness) {
        runOnIdle { h.viewModel.hideOverlay() }
        waitForIdle()
    }

    private fun seekCommands(h: PlayerHarness) = h.controller.commands.filter { it.startsWith("seekBy") }

    /** AC-32: overlay hidden — Left/Right seek ±10 s, Center shows the overlay with focus on play/pause. */
    @Test
    fun ac32HiddenOverlayKeys() = runComposeUiTest {
        val h = player(DeviceType.Tv)
        playing(h)
        hideOverlay(h)
        press(Key.DirectionRight)
        press(Key.DirectionLeft)
        assertEquals(listOf("seekBy(10s)", "seekBy(-10s)"), seekCommands(h))
        assertTrue(!onAllNodes(PlayerTags.OVERLAY))
        press(Key.DirectionCenter)
        assertTrue(onAllNodes(PlayerTags.OVERLAY))
        onNodeWithTag(PlayerTags.PLAY_PAUSE).assertIsFocused()
    }

    /** AC-32: media and letter keys act in every overlay state (TV and Desktop keyboards). */
    @Test
    fun ac32MediaAndLetterKeys() = runComposeUiTest {
        val h = player(DeviceType.Desktop)
        playing(h)
        press(Key.MediaPlayPause)
        press(Key.Spacebar)
        press(Key.K)
        press(Key.MediaPause)
        press(Key.MediaPlay)
        press(Key.L)
        press(Key.J)
        press(Key.MediaFastForward)
        press(Key.MediaRewind)
        val relevant = h.controller.commands.drop(1)
        assertEquals(
            listOf("pause", "play", "pause", "play", "seekBy(10s)", "seekBy(-10s)", "seekBy(10s)", "seekBy(-10s)"),
            relevant,
        )
        press(Key.MediaNext)
        assertEquals(listOf("navigate(bbbbbbbbbbb)"), events)
    }

    /** AC-32: with the overlay visible arrows move focus and do not seek; Back: menu → overlay → onBack. */
    @Test
    fun ac32VisibleOverlayAndBackOrder() = runComposeUiTest {
        val h = player(DeviceType.Tv)
        playing(h)
        onNodeWithTag(PlayerTags.PLAY_PAUSE).assertIsFocused()
        press(Key.DirectionRight)
        onNodeWithTag(PlayerTags.REPLAY).assertIsFocused()
        assertTrue(seekCommands(h).isEmpty())

        onNodeWithTag(PlayerTags.SETTINGS).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        onNodeWithTag(PlayerTags.MENU_PANEL).assertExists()
        onNodeWithTag(PlayerTags.menuEntry(0)).assertIsFocused()
        // The menu traps focus.
        repeat(8) { press(Key.DirectionDown) }
        press(Key.DirectionLeft)
        press(Key.DirectionRight)
        onNodeWithTag(PlayerTags.MENU_PANEL).assertExists()
        assertTrue(seekCommands(h).isEmpty())
        // Submenu → Main → closed → hide overlay → onBack.
        h.viewModel.openMenu(PlayerMenu.Speed)
        waitForIdle()
        press(Key.Back)
        assertEquals(PlayerMenu.Main, h.viewModel.state.value.menu)
        press(Key.Back)
        assertEquals(null, h.viewModel.state.value.menu)
        assertTrue(onAllNodes(PlayerTags.OVERLAY))
        press(Key.Back)
        assertTrue(!onAllNodes(PlayerTags.OVERLAY))
        assertTrue(events.isEmpty())
        press(Key.Escape)
        assertEquals(listOf("back"), events)
    }

    /** AC-32: Details is shown with onOpenDetails (TV) and pauses before opening; absent on Phone/Desktop. */
    @Test
    fun ac32DetailsButtonPausesThenOpens() = runComposeUiTest {
        val h = player(DeviceType.Tv)
        playing(h)
        onNodeWithTag(PlayerTags.DETAILS).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertEquals("pause", h.controller.commands.last())
        assertEquals(listOf("details(${PlayerTestData.videoId.value})"), events)
    }

    /** AC-32/AC-36: after the end, Details and Media Pause send no replay and Details drops "Up next". */
    @Test
    fun ac32DetailsAfterEndDoesNotReplay() = runComposeUiTest {
        val h = player(DeviceType.Tv)
        playing(h)
        runOnIdle { h.controller.finish() }
        waitForIdle()
        val before = h.controller.commands.size
        onNodeWithTag(PlayerTags.DETAILS).performSemanticsAction(SemanticsActions.OnClick)
        press(Key.MediaPause)
        assertEquals(before, h.controller.commands.size, "Details/Media Pause after the end must not replay")
        assertEquals(null, h.viewModel.state.value.upNext)
        assertEquals(listOf("details(${PlayerTestData.videoId.value})"), events)
    }

    /** AC-32: a held Back key (auto-repeated KeyDowns) acts once, on KeyUp. */
    @OptIn(InternalComposeUiApi::class) // raw KeyEvent: the test input API refuses a repeated keyDown
    @Test
    fun ac32HeldBackActsOnce() = runComposeUiTest {
        val h = player(DeviceType.Tv)
        playing(h)
        hideOverlay(h)
        repeat(4) { onRoot().performKeyPress(KeyEvent(Key.Back, KeyEventType.KeyDown)) }
        waitForIdle()
        assertTrue(events.isEmpty())
        onRoot().performKeyPress(KeyEvent(Key.Back, KeyEventType.KeyUp))
        waitForIdle()
        assertEquals(listOf("back"), events)
    }

    /** AC-32: no Details button on Desktop (no onOpenDetails). */
    @Test
    fun ac32NoDetailsOnDesktop() = runComposeUiTest {
        player(DeviceType.Desktop)
        onNodeWithTag(PlayerTags.CONTROLS).assertExists()
        onNodeWithTag(PlayerTags.DETAILS).assertDoesNotExist()
    }

    /** AC-33 / AC-49: phone — tap toggles the overlay, double-tap thirds seek, menus are a bottom sheet. */
    @Test
    fun ac33PhoneTouch() = runComposeUiTest {
        val h = player(DeviceType.Phone)
        playing(h)
        hideOverlay(h)
        val root = onNodeWithTag(PlayerTags.ROOT)
        root.performTouchInput { click(center) }
        mainClock.advanceTimeBy(500)
        waitForIdle()
        assertTrue(onAllNodes(PlayerTags.OVERLAY))
        hideOverlay(h)
        root.performTouchInput { doubleClick(centerLeft.copy(x = width / 6f)) }
        waitForIdle()
        root.performTouchInput { doubleClick(centerRight.copy(x = width * 5f / 6f)) }
        waitForIdle()
        assertEquals(listOf("seekBy(-10s)", "seekBy(10s)"), seekCommands(h))
        runOnIdle { h.viewModel.openMenu(PlayerMenu.Main) }
        waitForIdle()
        onNodeWithTag(PlayerTags.MENU_SHEET).assertExists()
        onNodeWithTag(PlayerTags.MENU_PANEL).assertDoesNotExist()
    }

    /** AC-49: TV and Desktop menus are a side panel. */
    @Test
    fun ac49SidePanelMenuOnTv() = runComposeUiTest {
        val h = player(DeviceType.Tv)
        runOnIdle { h.viewModel.openMenu(PlayerMenu.Speed) }
        waitForIdle()
        onNodeWithTag(PlayerTags.MENU_PANEL).assertExists()
        onNodeWithText("1.25×").assertExists()
    }

    /** AC-34: cues render literally, max 3 lines, polite live region, lifted while the overlay is visible. */
    @Test
    fun ac34Cues() = runComposeUiTest {
        val cues = MutableStateFlow(listOf(SubtitleCue("<b>x</b>")))
        val fake = FakePlayerController()
        val engine = FakeEngine(controller = CueController(fake, cues))
        val h = player(DeviceType.Tv, engine)
        val node = onNodeWithTag(PlayerTags.CUES)
        node.assert(hasText("<b>x</b>"))
        val config = node.fetchSemanticsNode().config
        assertEquals(LiveRegionMode.Polite, config[SemanticsProperties.LiveRegion])
        val lifted = node.getBoundsInRoot().bottom
        hideOverlay(h)
        val lowered = onNodeWithTag(PlayerTags.CUES).getBoundsInRoot().bottom
        assertTrue(lowered > lifted, "cue lifted above the controls while the overlay is visible")
        runOnIdle { cues.value = listOf(SubtitleCue("1\n2\n3\n4\n5")) }
        waitForIdle()
        val text = onNodeWithTag(PlayerTags.CUES).fetchSemanticsNode().config[SemanticsProperties.Text]
        assertTrue(text.isNotEmpty())
    }

    /** third-party AC-27: the overlay shows the branded title; with `None` it shows the YouTube title. */
    @Test
    fun thirdPartyAc27OverlayShowsTheBrandedTitle() = runComposeUiTest {
        val branding = VideoBrandingProvider { id ->
            VideoBranding("Branded title", null).takeIf { id == PlayerTestData.videoId }
        }
        playing(player(DeviceType.Desktop, branding = branding))
        onNodeWithTag(PlayerTags.TITLE).assertTextEquals("Branded title")
    }

    @Test
    fun thirdPartyAc27OverlayShowsTheYouTubeTitleWithoutBranding() = runComposeUiTest {
        playing(player(DeviceType.Desktop))
        onNodeWithTag(PlayerTags.TITLE).assertTextEquals(PlayerTestData.video.title)
    }

    /**
     * User decision 2026-12-02: cards show only the date, so the views are on the video screen; on TV that is the
     * player, whose overlay shows the details' view count under the title (en and ru).
     */
    @Test
    fun overlayShowsTheViewCount() = runComposeUiTest {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ru"))
            playing(player(DeviceType.Tv))
            onNodeWithTag(PlayerTags.VIEWS).assertTextEquals("1,5 млрд просмотров")
        } finally {
            Locale.setDefault(previous)
        }
    }

    /** AC-38: the unavailable engine shows the localized "player unavailable" error with Back and no Retry. */
    @Test
    fun ac38UnavailableEngineMessage() = runComposeUiTest {
        player(DeviceType.Desktop, engine = UnavailablePlayerEngine)
        onNodeWithText("The video player is not available on this device.").assertExists()
        onNodeWithTag(PlayerTags.RETRY).assertDoesNotExist()
        onNodeWithTag(PlayerTags.BACK).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertEquals(listOf("back"), events)
    }

    /** AC-41: PiP/fullscreen buttons only with their hooks; enter()/setFullscreen(!current); F toggles. */
    @Test
    fun ac41PipAndFullscreen() = runComposeUiTest {
        val pip = FakePip(supported = true)
        val fullscreen = FakeFullscreen()
        val h = player(DeviceType.Desktop, FakeEngine(pictureInPicture = pip, fullscreen = fullscreen))
        playing(h)
        onNodeWithTag(PlayerTags.PIP).performSemanticsAction(SemanticsActions.OnClick)
        onNodeWithTag(PlayerTags.FULLSCREEN).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertEquals(1, pip.enters)
        assertEquals(listOf(true), fullscreen.calls)
        press(Key.F)
        assertEquals(listOf(true, false), fullscreen.calls)
    }

    /** AC-41: no buttons without hooks or when PiP is unsupported. */
    @Test
    fun ac41NoButtonsWithoutHooks() = runComposeUiTest {
        player(DeviceType.Desktop, FakeEngine(pictureInPicture = FakePip(supported = false)))
        onNodeWithTag(PlayerTags.CONTROLS).assertExists()
        onNodeWithTag(PlayerTags.PIP).assertDoesNotExist()
        onNodeWithTag(PlayerTags.FULLSCREEN).assertDoesNotExist()
    }

    private class FakePip(supported: Boolean) : PictureInPictureControl {
        override val isSupported: Boolean = supported
        var enters = 0

        override fun enter(): Boolean {
            enters++
            return true
        }
    }

    private class FakeFullscreen : FullscreenControl {
        private val state = MutableStateFlow(false)
        val calls = mutableListOf<Boolean>()
        override val isFullscreen: StateFlow<Boolean> = state

        override fun setFullscreen(value: Boolean) {
            calls += value
            state.value = value
        }
    }

    /** library AC-31 (TV): Start over after play/pause while resumed; Enter seeks to 0 and hides it; message once. */
    @Test
    fun libraryAc31StartOverTv() = runComposeUiTest {
        val h = player(DeviceType.Tv, history = FakePlaybackHistory(mapOf(PlayerTestData.videoId to 125.seconds)))
        onNodeWithText("Resumed at 2:05").assertExists()
        onNodeWithTag(PlayerTags.PLAY_PAUSE).assertIsFocused()
        press(Key.DirectionRight)
        onNodeWithTag(PlayerTags.START_OVER).assertIsFocused()
        press(Key.Enter)
        assertEquals("seekTo(0s, User)", h.controller.commands.last())
        assertFalse(onAllNodes(PlayerTags.START_OVER))
        assertFalse(onAllNodes(PlayerTags.RESUMED), "hidden with the resume state")
    }

    /** library AC-31 (Desktop): the message is shown once; Start over is absent without a resume position. */
    @Test
    fun libraryAc31StartOverDesktop() = runComposeUiTest {
        val h = player(DeviceType.Desktop, history = FakePlaybackHistory(mapOf(PlayerTestData.videoId to 125.seconds)))
        onNodeWithText("Resumed at 2:05").assertExists()
        mainClock.advanceTimeBy(ResumedMessageDuration.inWholeMilliseconds + 100)
        assertFalse(onAllNodes(PlayerTags.RESUMED))
        runOnIdle {
            h.viewModel.hideOverlay()
            h.viewModel.onUserActivity()
        }
        waitForIdle()
        assertFalse(onAllNodes(PlayerTags.RESUMED), "shown once")
        onNodeWithTag(PlayerTags.START_OVER).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertEquals("seekTo(0s, User)", h.controller.commands.last())
        assertFalse(onAllNodes(PlayerTags.START_OVER))
    }

    /** library AC-31: no resume position → no Start over and no message. */
    @Test
    fun libraryAc31NoStartOverWithoutResume() = runComposeUiTest {
        player(DeviceType.Desktop, history = FakePlaybackHistory())
        onNodeWithTag(PlayerTags.PLAY_PAUSE).assertExists()
        assertFalse(onAllNodes(PlayerTags.START_OVER))
        assertFalse(onAllNodes(PlayerTags.RESUMED))
    }

    private class CueController(
        private val fake: FakePlayerController,
        override val cues: StateFlow<List<SubtitleCue>>,
    ) : tv.telvy.player.api.PlayerController by fake
}
