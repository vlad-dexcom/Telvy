package tv.telvy.feature.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.resetMain
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * tv-performance AC-20/AC-21 (player-overlay-restyle §3.9.1): playback progress recomposes only the time label (the
 * seek bar reads it in the draw phase), and showing/hiding the overlay neither creates nor recomposes it.
 */
@Suppress("TooManyFunctions") // one test per AC-20/AC-21 case plus the harness
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class PlayerPerformanceTest {
    private val previousLocale = Locale.getDefault()
    private val probe = PlayerCompositionProbe()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun tearDown() {
        Locale.setDefault(previousLocale)
        Dispatchers.resetMain()
    }

    private fun ComposeUiTest.player(deviceType: DeviceType = DeviceType.Tv): PlayerHarness {
        val engine = FakeEngine()
        val h = runOnIdle { PlayerHarness(engine = engine) }
        val (width, height) = if (deviceType == DeviceType.Phone) 360 to 640 else 1920 to 1080
        setContent {
            Box(Modifier.requiredSize(width.dp, height.dp)) {
                CompositionLocalProvider(LocalPlayerProbe provides probe) {
                    TelvyRoot(deviceType = deviceType) {
                        PlayerScreen(
                            viewModel = h.viewModel,
                            surfaceRenderer = engine.surfaceRenderer,
                            onNavigate = {},
                            onOpenChannel = {},
                            onBack = {},
                        )
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { h.controller.becomeReady() }
        waitForIdle()
        return h
    }

    private fun ComposeUiTest.exists(tag: String): Boolean = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.time(): String =
        onNodeWithTag(PlayerTags.TIME).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString()

    private fun ComposeUiTest.advance(h: PlayerHarness, seconds: Double) {
        runOnIdle {
            h.viewModel.onUserActivity()
            h.controller.advanceTo(seconds.seconds)
        }
        waitForIdle()
    }

    /** AC-20: 20 progress ticks recompose the time label only, never the overlay or its controls. */
    @Test
    fun ac20ProgressRecomposesOnlyTheTimeLabelTv() = runComposeUiTest { progressTicks(DeviceType.Tv) }

    /** AC-20 on Phone, whose centre controls sit outside the bottom panel. */
    @Test
    fun ac20ProgressRecomposesOnlyTheTimeLabelPhone() = runComposeUiTest { progressTicks(DeviceType.Phone) }

    private fun ComposeUiTest.progressTicks(device: DeviceType) {
        val h = player(device)
        advance(h, 1.0)
        val overlay = probe.overlayCompositions
        val controls = probe.controlsCompositions
        val time = probe.timeCompositions
        // Four ticks per second, as Media3PlayerController reports progress.
        for (tick in 1..20) advance(h, 1 + tick * 0.25)
        assertEquals(overlay, probe.overlayCompositions, "$device: overlay recomposed by progress")
        assertEquals(controls, probe.controlsCompositions, "$device: controls recomposed by progress")
        assertEquals(5, probe.timeCompositions - time, "$device: the time label recomposes once per second")
        assertTrue(time().startsWith("0:06"), "$device: ${time()}")
    }

    /** AC-21: the overlay is created once; hiding and showing it 4× recomposes neither it nor its controls. */
    @Test
    fun ac21OverlayIsComposedOnce() = runComposeUiTest {
        val h = player()
        assertEquals(1, probe.overlayCreations)
        val overlay = probe.overlayCompositions
        val controls = probe.controlsCompositions
        repeat(4) {
            runOnIdle { h.viewModel.hideOverlay() }
            waitForIdle()
            assertFalse(exists(PlayerTags.OVERLAY), "hidden overlay has no semantics")
            assertFalse(exists(PlayerTags.PLAY_PAUSE), "hidden overlay has no semantics")
            onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
            waitForIdle()
            assertTrue(exists(PlayerTags.OVERLAY))
            onNodeWithTag(PlayerTags.PLAY_PAUSE).assertIsFocused()
        }
        assertEquals(1, probe.overlayCreations, "overlay created again on show")
        assertEquals(overlay, probe.overlayCompositions, "overlay recomposed by show/hide")
        assertEquals(controls, probe.controlsCompositions, "controls recomposed by show/hide")
    }

    /**
     * AC-21: hidden, the overlay is never entered by focus search (Tab is not a player key and reaches the focus
     * system), the root handler still gets the keys, and Center shows it with play/pause focused.
     */
    @Test
    fun ac21HiddenOverlayTakesNoFocus() = runComposeUiTest {
        val h = player()
        runOnIdle { h.viewModel.hideOverlay() }
        waitForIdle()
        repeat(3) {
            onRoot().performKeyInput { pressKey(Key.Tab) }
            waitForIdle()
        }
        assertFalse(exists(PlayerTags.OVERLAY))
        onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals(listOf("seekBy(10s)"), h.controller.commands.filter { it.startsWith("seekBy") })
        assertFalse(exists(PlayerTags.OVERLAY), "a hidden seek does not show the overlay")
        onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        waitForIdle()
        onNodeWithTag(PlayerTags.PLAY_PAUSE).assertIsFocused()
    }

    /** F3: while hidden, progress is frozen (no recomposition); on show the label is current at once. */
    @Test
    fun progressIsFrozenWhileHidden() = runComposeUiTest {
        val h = player()
        runOnIdle { h.viewModel.hideOverlay() }
        waitForIdle()
        val time = probe.timeCompositions
        for (tick in 1..12) {
            runOnIdle { h.controller.advanceTo(tick.seconds) }
            waitForIdle()
        }
        assertEquals(time, probe.timeCompositions, "hidden time label recomposed")
        runOnIdle { h.viewModel.onUserActivity() }
        waitForIdle()
        assertTrue(time().startsWith("0:12"), time())
    }
}
