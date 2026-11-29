package tv.telvy.player.api

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.player.testing.FakeFrameRateController
import tv.telvy.player.testing.FakePlayerController
import tv.telvy.player.testing.PlayerFixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class FrameRateTest {
    private fun modes(vararg rates: Float, width: Int = 3840, height: Int = 2160) =
        rates.mapIndexed { i, r -> DisplayMode(i + 1, width, height, r) }

    private fun best(rate: Float, modes: List<DisplayMode>) = FrameRateMatcher.bestMode(rate, modes, modes.first())

    @Test
    fun ac24MatcherPicksExactMultiplesAndNtscVariants() {
        val all = modes(23.976f, 24f, 25f, 29.97f, 30f, 50f, 59.94f, 60f)
        mapOf(23.976f to 23.976f, 24f to 24f, 25f to 25f, 29.97f to 29.97f, 30f to 30f, 59.94f to 59.94f, 60f to 60f)
            .forEach { (rate, expected) -> assertEquals(expected, best(rate, all)?.refreshRate, "rate $rate") }
        val pal = modes(50f, 59.94f, 60f)
        assertEquals(50f, best(25f, pal)?.refreshRate)
        assertEquals(59.94f, best(29.97f, pal)?.refreshRate)
        assertEquals(60f, best(30f, pal)?.refreshRate)
        assertNull(best(24f, pal))
        assertEquals(23.976f, best(24f, modes(23.976f, 60f))?.refreshRate)
    }

    @Test
    fun ac25MatcherKeepsResolutionAndReturnsNullWithoutMatch() {
        val current = DisplayMode(1, 1920, 1080, 60f)
        val other = modes(24f, width = 3840, height = 2160)
        assertNull(FrameRateMatcher.bestMode(24f, listOf(current) + other, current))
        val same = DisplayMode(2, 1920, 1080, 24f)
        assertEquals(same, FrameRateMatcher.bestMode(24f, listOf(current) + other + same, current))
        assertNull(FrameRateMatcher.bestMode(24f, emptyList(), current))
        assertNull(FrameRateMatcher.bestMode(24f, listOf(DisplayMode(3, 1920, 1080, 50f)), null))
        assertNull(FrameRateMatcher.bestMode(Float.NaN, listOf(current), current))
    }

    private class Setup(
        scope: TestScope,
        enabled: Boolean,
        pause: Duration = Duration.ZERO,
        supported: Boolean = true,
        afrScope: CoroutineScope = scope.backgroundScope,
    ) {
        val current = DisplayMode(1, 3840, 2160, 60f)
        val display = FakeFrameRateController(listOf(current, DisplayMode(2, 3840, 2160, 23.976f)), current, supported)
        val player = FakePlayerController(scheduler = scope.testScheduler)
        val settings = MutableStateFlow(AfrSettings(enabled = enabled, pauseDuringSwitch = pause))
        val afr = AutoFrameRate(player, display, settings, afrScope)

        fun start(fps: Float, playWhenReady: Boolean = true) {
            player.load(PlayerFixtures.vodItem(), PlayerFixtures.preferences, playWhenReady = playWhenReady)
            player.becomeReady(currentFormat(fps))
        }

        fun currentFormat(fps: Float) =
            CurrentFormat(null, 3840, 2160, fps, false, DecoderKind.Hardware, null, null)
    }

    @Test
    fun ac26SwitchesOnlyWhenEnabledAndNeeded() = runTest {
        val disabled = Setup(this, enabled = false)
        disabled.start(23.976f)
        runCurrent()
        assertTrue(disabled.display.switches.isEmpty())
        disabled.player.release()

        val enabled = Setup(this, enabled = true)
        enabled.start(23.976f)
        runCurrent()
        enabled.player.becomeReady(enabled.currentFormat(23.976f))
        runCurrent()
        assertEquals(listOf(23.976f), enabled.display.switches.map { it.refreshRate })
        enabled.player.release()

        val matching = Setup(this, enabled = true)
        matching.start(60f)
        runCurrent()
        assertTrue(matching.display.switches.isEmpty())
        matching.player.release()
    }

    @Test
    fun ac27PausesDuringSwitchOnlyWhenPlaying() = runTest {
        val playing = Setup(this, enabled = true, pause = 2.seconds)
        playing.start(23.976f)
        runCurrent()
        assertEquals(listOf("load(${PlayerFixtures.videoId})", "pause"), playing.player.commands)
        assertEquals(1, playing.display.switches.size)
        advanceTimeBy(1_900.milliseconds)
        runCurrent()
        assertFalse(playing.player.state.value.playWhenReady)
        advanceTimeBy(200.milliseconds)
        runCurrent()
        assertEquals("play", playing.player.commands.last())
        assertTrue(playing.player.state.value.isPlaying)
        playing.player.release()

        val paused = Setup(this, enabled = true, pause = 2.seconds)
        paused.start(23.976f, playWhenReady = false)
        runCurrent()
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(1, paused.display.switches.size)
        assertEquals(listOf("load(${PlayerFixtures.videoId})"), paused.player.commands)
        assertFalse(paused.player.state.value.playWhenReady)
        paused.player.release()
    }

    @Test
    fun ac28RestoresOnIdleReleaseAndCloseOnlyAfterSwitch() = runTest {
        val noSwitch = Setup(this, enabled = true)
        noSwitch.start(60f)
        runCurrent()
        noSwitch.player.stop()
        runCurrent()
        noSwitch.afr.close()
        runCurrent()
        assertEquals(0, noSwitch.display.restoreCount)

        val idle = Setup(this, enabled = true)
        idle.start(23.976f)
        runCurrent()
        idle.player.stop()
        runCurrent()
        assertEquals(1, idle.display.restoreCount)

        val released = Setup(this, enabled = true)
        released.start(23.976f)
        runCurrent()
        released.player.release()
        runCurrent()
        assertEquals(1, released.display.restoreCount)

        val closed = Setup(this, enabled = true)
        closed.start(23.976f)
        runCurrent()
        closed.afr.close()
        runCurrent()
        assertEquals(1, closed.display.restoreCount)
        closed.player.release()

        // The owner's scope is cancelled before (or instead of) close(), e.g. viewModelScope in onCleared().
        val ownerScope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val cancelled = Setup(this, enabled = true, afrScope = ownerScope)
        cancelled.start(23.976f)
        runCurrent()
        assertEquals(1, cancelled.display.switches.size)
        ownerScope.cancel()
        cancelled.afr.close()
        runCurrent()
        assertEquals(1, cancelled.display.restoreCount)
        cancelled.afr.close()
        runCurrent()
        assertEquals(1, cancelled.display.restoreCount)
        cancelled.player.release()

        assertFalse(NoOpFrameRateController.isSupported)
        val player = FakePlayerController(scheduler = testScheduler)
        val afr = AutoFrameRate(player, NoOpFrameRateController, MutableStateFlow(AfrSettings(true)), backgroundScope)
        player.load(PlayerFixtures.vodItem(), PlayerFixtures.preferences)
        player.becomeReady(Setup(this, enabled = false).currentFormat(23.976f))
        runCurrent()
        afr.close()
        player.release()

        val unsupported = Setup(this, enabled = true, supported = false)
        unsupported.start(23.976f)
        runCurrent()
        assertTrue(unsupported.display.switches.isEmpty())
        unsupported.player.release()
    }

    @Test
    fun ac27DoesNotResumeWhenTheUserResumedOrTheItemEndedDuringTheSwitch() = runTest {
        val userPlayed = Setup(this, enabled = true, pause = 2.seconds)
        userPlayed.start(23.976f)
        runCurrent()
        userPlayed.player.play()
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(1, userPlayed.player.commands.count { it == "play" })
        userPlayed.player.release()

        val ended = Setup(this, enabled = true, pause = 2.seconds)
        ended.start(23.976f)
        runCurrent()
        ended.player.finish()
        advanceTimeBy(3.seconds)
        runCurrent()
        assertTrue("play" !in ended.player.commands)
        ended.player.release()
    }
}
