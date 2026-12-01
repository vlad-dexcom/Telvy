package tv.telvy.feature.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.ui.TelvyFormat
import tv.telvy.core.ui.component.LocalModalOpen
import tv.telvy.core.ui.component.ModalStack
import tv.telvy.core.ui.component.TelvyDialog
import tv.telvy.data.youtube.api.Chapter
import tv.telvy.player.testing.PlayerFixtures
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** progressive-seek PR-1 on the screen (TV keys): AC-2, AC-7…AC-13. */
@Suppress("TooManyFunctions")
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class ProgressiveSeekScreenTest {
    private val previousLocale = Locale.getDefault()
    private val events = mutableListOf<String>()
    private val probe = PlayerCompositionProbe()
    private var dialog by mutableStateOf(false)

    /** The view model's clock: its hold timer runs on Main, which the Compose test clock does not drive. */
    private val scheduler = TestCoroutineScheduler()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun tearDown() {
        Locale.setDefault(previousLocale)
        Dispatchers.resetMain()
    }

    /** A TV player at [position] of a [duration] item, playing; the overlay hidden unless [overlay]. */
    @Suppress("LongParameterList")
    private fun ComposeUiTest.player(
        duration: Duration = 2.hours,
        position: Duration = 10.minutes,
        overlay: Boolean = false,
        live: Boolean = false,
        chapters: List<Chapter> = emptyList(),
        device: DeviceType = DeviceType.Tv,
    ): PlayerHarness {
        val source = PlayerTestData.source().apply {
            val video = PlayerTestData.video.let { if (live) it.copy(isLive = true, duration = null) else it }
            videoDetailsResult = AppResult.Success(PlayerTestData.details.copy(video = video, chapters = chapters))
            if (live) {
                val liveStreams = PlayerFixtures.liveItem(PlayerTestData.videoId).streams.copy(isLive = true)
                streamsResult = AppResult.Success(liveStreams)
            }
        }
        Dispatchers.setMain(UnconfinedTestDispatcher(scheduler))
        val h = runOnIdle { PlayerHarness(source = source) }
        val modals = ModalStack()
        setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f),
                LocalPlayerProbe provides probe,
                LocalModalOpen provides modals,
            ) {
                Box(Modifier.requiredSize(960.dp, 540.dp)) {
                    TelvyRoot(deviceType = device) {
                        PlayerScreen(
                            viewModel = h.viewModel,
                            surfaceRenderer = h.engine.surfaceRenderer,
                            onNavigate = {},
                            onOpenChannel = {},
                            onBack = { events += "back" },
                        )
                        if (dialog) {
                            // Stands in for the remote-control pairing prompt: a modal that takes focus.
                            val ok = remember { FocusRequester() }
                            TelvyDialog("Pair?", ok, onDismissRequest = { dialog = false }) {
                                TelvyButton(onClick = {}, modifier = Modifier.focusRequester(ok)) { TelvyText("OK") }
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle {
            h.controller.becomeReady()
            if (!live) {
                h.controller.setDuration(duration)
                h.controller.advanceTo(position)
            }
            if (!overlay) h.viewModel.hideOverlay()
        }
        waitForIdle()
        return h
    }

    private fun ComposeUiTest.down(key: Key) {
        onRoot().performKeyInput { keyDown(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.up(key: Key) {
        onRoot().performKeyInput { keyUp(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.tap(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    /** Lets [millis] pass for the view model and the screen, in [Step]s so neither runs far ahead of the other. */
    private fun ComposeUiTest.hold(millis: Long) {
        val start = mainClock.currentTime
        var passed = 0L
        while (passed < millis) {
            val step = minOf(Step, millis - passed)
            passed += step
            scheduler.advanceTimeBy(step)
            scheduler.runCurrent()
            // waitForIdle may already have moved the Compose clock on by a frame.
            val behind = start + passed - mainClock.currentTime
            if (behind > 0) mainClock.advanceTimeBy(behind)
            waitForIdle()
        }
    }

    private fun ComposeUiTest.exists(tag: String): Boolean =
        onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.text(tag: String): String =
        onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString()

    private fun PlayerHarness.seeks() = controller.commands.filter { it.startsWith("seek") }

    /** From play/pause, Down focuses the seek bar (player-overlay-restyle §3.3). */
    private fun ComposeUiTest.focusSeekBar() {
        tap(Key.DirectionDown)
        onNodeWithTag(PlayerTags.SEEK_BAR).assertIsFocused()
    }

    /** AC-2: a tap of every seek key (overlay hidden, seek bar focused) sends one seekBy(±10s) and no seekTo. */
    @Test
    fun progressiveSeekAc2TapsSeekOnceOnRelease() = runComposeUiTest {
        val h = player()
        val keys = listOf(
            Key.DirectionRight to "seekBy(10s)",
            Key.DirectionLeft to "seekBy(-10s)",
            Key.MediaFastForward to "seekBy(10s)",
            Key.MediaRewind to "seekBy(-10s)",
            Key.L to "seekBy(10s)",
            Key.J to "seekBy(-10s)",
        )
        keys.forEach { (key, command) ->
            val before = h.seeks().size
            down(key)
            assertEquals(before, h.seeks().size, "$key: nothing on KeyDown")
            up(key)
            assertEquals(listOf(command), h.seeks().drop(before), "$key")
        }
        runOnIdle { h.viewModel.onUserActivity() }
        waitForIdle()
        focusSeekBar()
        tap(Key.DirectionRight)
        tap(Key.DirectionLeft)
        assertEquals(listOf("seekBy(10s)", "seekBy(-10s)"), h.seeks().takeLast(2))
        assertTrue(h.seeks().none { it.startsWith("seekTo") })
    }

    /** AC-7: Back during a hold cancels only (no seek, overlay and route unchanged); a later Back leaves. */
    @Test
    fun progressiveSeekAc7BackCancelsTheHold() = runComposeUiTest {
        val h = player()
        down(Key.DirectionRight)
        hold(2000)
        tap(Key.Back)
        assertNull(h.viewModel.scrub.value)
        up(Key.DirectionRight)
        assertEquals(emptyList(), h.seeks())
        assertFalse(h.viewModel.state.value.overlayVisible)
        assertEquals(emptyList(), events)
        tap(Key.Back)
        assertEquals(listOf("back"), events)
    }

    /** AC-7: Esc during a hold on the visible seek bar cancels; the overlay and focus stay. */
    @Test
    fun progressiveSeekAc7EscapeCancelsOnTheSeekBar() = runComposeUiTest {
        val v = player(overlay = true)
        focusSeekBar()
        down(Key.DirectionLeft)
        hold(2000)
        tap(Key.Escape)
        up(Key.DirectionLeft)
        assertEquals(emptyList(), v.seeks())
        assertTrue(v.viewModel.state.value.overlayVisible, "the overlay stays")
        onNodeWithTag(PlayerTags.SEEK_BAR).assertIsFocused()
    }

    /** AC-7: a modal (the pairing prompt) taking focus during a hold cancels the scrub. */
    @Test
    fun progressiveSeekAc7ModalCancels() = runComposeUiTest {
        val h = player()
        down(Key.DirectionRight)
        hold(2000)
        dialog = true
        waitForIdle()
        assertNull(h.viewModel.scrub.value)
        up(Key.DirectionRight)
        hold(1000)
        assertEquals(emptyList(), h.seeks())
    }

    /** AC-7: Media Play/Pause commits once and then toggles; focus moving off the seek bar commits. */
    @Test
    fun progressiveSeekAc7OtherKeysAndFocusLossCommit() = runComposeUiTest {
        val h = player()
        down(Key.DirectionRight)
        hold(2000)
        val before = h.controller.commands.size
        tap(Key.MediaPlayPause)
        val commands = h.controller.commands.drop(before)
        assertEquals(2, commands.size, "$commands")
        assertTrue(commands[0].startsWith("seekTo("), "$commands")
        assertEquals("pause", commands[1])
        up(Key.DirectionRight)
        assertEquals(1, h.seeks().size, "the KeyUp after the commit sends nothing")

        runOnIdle { h.viewModel.onUserActivity() }
        waitForIdle()
        focusSeekBar()
        down(Key.DirectionRight)
        hold(2000)
        onNodeWithTag(PlayerTags.PLAY_PAUSE).requestFocus()
        waitForIdle()
        assertNull(h.viewModel.scrub.value)
        assertEquals(2, h.seeks().size)
        assertTrue(h.seeks().last().startsWith("seekTo("))
        up(Key.DirectionRight)
        assertEquals(2, h.seeks().size)
    }

    /** AC-8: a held Right on a live item (auto-repeats over 1 s) seeks once; no scrub, no SEEK_DELTA. */
    @Test
    fun progressiveSeekAc8LiveHoldSeeksOnce() = runComposeUiTest {
        val h = player(live = true)
        // The key injection repeats a held key (KeyDown events) while event time advances.
        onRoot().performKeyInput {
            keyDown(Key.DirectionRight)
            advanceEventTime(1000)
        }
        waitForIdle()
        assertNull(h.viewModel.scrub.value)
        assertFalse(exists(PlayerTags.SEEK_DELTA))
        up(Key.DirectionRight)
        assertEquals(listOf("seekBy(10s)"), h.seeks())
        assertFalse(exists(PlayerTags.SEEK_DELTA))
    }

    /** AC-9: hidden overlay: SEEK_FLASH and SEEK_DELTA, never OVERLAY; the flash hides 1.5 s after the commit. */
    @Test
    fun progressiveSeekAc9HiddenOverlayHold() = runComposeUiTest {
        val h = player()
        down(Key.DirectionRight)
        assertTrue(exists(PlayerTags.SEEK_FLASH))
        assertTrue(exists(PlayerTags.SEEK_DELTA))
        hold(3000)
        assertTrue(exists(PlayerTags.SEEK_FLASH), "the flash stays while holding")
        assertFalse(exists(PlayerTags.OVERLAY), "overlay ${h.viewModel.state.value.overlayVisible}")
        up(Key.DirectionRight)
        assertFalse(exists(PlayerTags.SEEK_DELTA))
        hold(SeekFlashDuration.inWholeMilliseconds - 200)
        assertTrue(exists(PlayerTags.SEEK_FLASH))
        hold(400)
        assertFalse(exists(PlayerTags.SEEK_FLASH))
        assertFalse(exists(PlayerTags.OVERLAY))
        assertEquals(1, h.seeks().size)
    }

    /** AC-9: visible overlay: a 6 s hold on the seek bar keeps the overlay and focus; on a control arrows move. */
    @Test
    fun progressiveSeekAc9VisibleOverlayHold() = runComposeUiTest {
        val h = player(overlay = true)
        onNodeWithTag(PlayerTags.PLAY_PAUSE).assertIsFocused()
        down(Key.DirectionRight)
        assertNull(h.viewModel.scrub.value, "focus moved instead")
        up(Key.DirectionRight)
        onNodeWithTag(PlayerTags.REPLAY).assertIsFocused()
        tap(Key.DirectionLeft)
        focusSeekBar()
        down(Key.DirectionRight)
        hold(6000)
        assertTrue(exists(PlayerTags.OVERLAY))
        assertTrue(exists(PlayerTags.SEEK_DELTA))
        assertFalse(exists(PlayerTags.SEEK_FLASH), "flash ${h.viewModel.state.value.overlayVisible}")
        onNodeWithTag(PlayerTags.SEEK_BAR).assertIsFocused()
        up(Key.DirectionRight)
        assertEquals(1, h.seeks().size)
        assertTrue(exists(PlayerTags.OVERLAY))
        onNodeWithTag(PlayerTags.SEEK_BAR).assertIsFocused()
    }

    /** AC-10: the pill shows "+delta · 2 min", TIME the target; inside the bar, unfocusable, no live region. */
    @Test
    fun progressiveSeekAc10Indicator() = runComposeUiTest {
        val h = player(overlay = true)
        focusSeekBar()
        down(Key.DirectionRight)
        hold(3500)
        val scrub = assertNotNullScrub(h)
        val delta = TelvyFormat.duration(scrub.delta)
        assertEquals("+$delta \u00B7 2 min", text(PlayerTags.SEEK_DELTA))
        assertEquals("${TelvyFormat.duration(scrub.target)} / 2:00:00", text(PlayerTags.TIME))
        val pill = onNodeWithTag(PlayerTags.SEEK_DELTA).fetchSemanticsNode()
        assertEquals(listOf("Seek forward $delta"), pill.config[SemanticsProperties.ContentDescription])
        assertNull(pill.config.getOrNull(SemanticsProperties.LiveRegion))
        assertFalse(pill.subtree().any { it.config.getOrNull(SemanticsProperties.Focused) != null })
        val bar = onNodeWithTag(PlayerTags.SEEK_BAR).getBoundsInRoot()
        val bounds = onNodeWithTag(PlayerTags.SEEK_DELTA).getBoundsInRoot()
        assertTrue(bounds.left >= bar.left && bounds.right <= bar.right, "$bounds in $bar")
        assertTrue(bounds.bottom <= bar.top, "above the bar: $bounds, $bar")
        up(Key.DirectionRight)
    }

    private fun assertNotNullScrub(h: PlayerHarness): SeekScrub = kotlin.test.assertNotNull(h.viewModel.scrub.value)

    private fun SemanticsNode.subtree(): List<SemanticsNode> = listOf(this) + children.flatMap { it.subtree() }

    /** AC-11: the chapter title follows the preview into the next chapter before the release. */
    @Test
    fun progressiveSeekAc11ChapterFollowsThePreview() = runComposeUiTest {
        val chapters = listOf(
            Chapter(Duration.ZERO, "Intro"),
            Chapter(60.seconds, "Middle"),
            Chapter(120.seconds, "End")
        )
        val h = player(duration = 10.minutes, position = 50.seconds, overlay = true, chapters = chapters)
        assertEquals("Intro", text(PlayerTags.CHAPTER_TITLE))
        focusSeekBar()
        down(Key.DirectionRight)
        hold(1000)
        assertTrue(assertNotNullScrub(h).target in 60.seconds..<120.seconds)
        assertEquals("Middle", text(PlayerTags.CHAPTER_TITLE))
        assertEquals(emptyList(), h.seeks())
        up(Key.DirectionRight)
    }

    /** AC-12: a 3 s hold recomposes neither the overlay nor the controls; the pill and TIME once per tick at most. */
    @Test
    fun progressiveSeekAc12HoldPerformance() = runComposeUiTest {
        val h = player(overlay = true)
        focusSeekBar()
        val overlay = probe.overlayCompositions
        val controls = probe.controlsCompositions
        down(Key.DirectionRight)
        val delta = probe.seekDeltaCompositions
        val time = probe.timeCompositions
        hold(3000)
        assertEquals(overlay, probe.overlayCompositions, "overlay recomposed")
        assertEquals(controls, probe.controlsCompositions, "controls recomposed")
        assertTrue(probe.seekDeltaCompositions - delta in 1..11, "pill: ${probe.seekDeltaCompositions - delta}")
        assertTrue(probe.timeCompositions - time in 1..11, "time: ${probe.timeCompositions - time}")
        up(Key.DirectionRight)

        runOnIdle { h.viewModel.hideOverlay() }
        waitForIdle()
        val hidden = probe.overlayCompositions
        val hiddenTime = probe.timeCompositions
        down(Key.DirectionRight)
        hold(3000)
        up(Key.DirectionRight)
        assertEquals(hidden, probe.overlayCompositions, "hidden overlay recomposed")
        // Only the SEEK_FLASH time label (one per tick); the hidden overlay's is frozen.
        assertTrue(probe.timeCompositions - hiddenTime <= 12, "time: ${probe.timeCompositions - hiddenTime}")
        assertTrue(PlayerUiState::class.java.declaredFields.none { "scrub" in it.name.lowercase() })
    }

    /** AC-13: the focused seek bar's hint, localized. */
    @Test
    fun progressiveSeekAc13SeekBarHint() {
        listOf(
            Locale.ENGLISH to "◀ ▶ Seek, hold to speed up",
            Locale.forLanguageTag("ru") to "◀ ▶ Перемотка, удерживайте для ускорения"
        )
            .forEach { (locale, hint) ->
                Locale.setDefault(locale)
                runComposeUiTest {
                    player(overlay = true)
                    focusSeekBar()
                    val hints = onNodeWithTag(PlayerTags.KEY_HINTS, useUnmergedTree = true).fetchSemanticsNode()
                        .children.map { it.config[SemanticsProperties.ContentDescription].joinToString() }
                    assertEquals(hint, hints.first())
                }
            }
    }

    private companion object {
        const val Step = 50L
    }
}
