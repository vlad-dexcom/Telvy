@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.data.remote.testing.FakeRemotePlaybackHub
import tv.telvy.data.youtube.testing.FakePlaybackHistory
import tv.telvy.data.youtube.testing.PlaybackEvent
import tv.telvy.player.api.PlayerError
import tv.telvy.player.testing.PlayerFixtures
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** progressive-seek §3.1–§3.6: the step model and the view model's seek gestures (AC-1, AC-3…AC-8). */
@Suppress("TooManyFunctions")
class ProgressiveSeekTest {
    private val previousSink = Log.sink

    /** Android host tests have no android.util.Log: the playback-error case logs. */
    @BeforeTest
    fun setUp() {
        Log.sink = RecordingLogSink()
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        Log.sink = previousSink
    }

    private val harnesses = mutableListOf<PlayerHarness>()

    /** Clears every harness, also after a failed assertion: an active hold ticks until it is cancelled. */
    private fun test(block: suspend TestScope.() -> Unit) = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            block()
        } finally {
            harnesses.forEach { it.clear() }
        }
    }

    /** Advances virtual time by [d] and runs what became due at its end. */
    private fun TestScope.advance(d: Duration) {
        advanceTimeBy(d)
        runCurrent()
    }

    /** A ready, playing item of [duration] at [position]. */
    private fun player(
        duration: Duration = 2.hours,
        position: Duration = 10.minutes,
        history: FakePlaybackHistory = FakePlaybackHistory(),
        remote: FakeRemotePlaybackHub? = null,
    ): PlayerHarness {
        val h = PlayerHarness(history = history, remote = remote).also { harnesses += it }
        h.controller.setDuration(duration)
        h.controller.becomeReady()
        h.controller.advanceTo(position)
        return h
    }

    private fun PlayerHarness.seeks(): List<String> = controller.commands.filter { it.startsWith("seek") }

    private fun PlayerHarness.scrub(): SeekScrub? = viewModel.scrub.value

    private fun FakePlaybackHistory.seeks() = events.filterIsInstance<PlaybackEvent.Seek>()

    /** The preview after [ticks] ticks of a hold from [start] on a [duration] item (one step per tick, §3.1). */
    private fun expectedTarget(start: Duration, ticks: Int, duration: Duration, sign: Int = 1): Duration =
        (1..ticks).fold(start) { t, k -> t + ProgressiveSeek.step(ProgressiveSeek.Tick * k, duration) * sign }

    /** AC-1: the §3.1 table, the bounds and a zero duration. */
    @Test
    fun progressiveSeekAc1StepModel() {
        val held = listOf(0, 1, 2, 3, 4, 5, 60).map { it.seconds }
        val table = mapOf(
            3.minutes to listOf(10, 10, 10, 10, 10, 10, 10).map { it.seconds },
            10.minutes to listOf(10, 12, 12, 12, 12, 12, 12).map { it.seconds },
            30.minutes to listOf(10, 30, 36, 36, 36, 36, 36).map { it.seconds },
            2.hours to listOf(10, 30, 60, 120, 144, 144, 144).map { it.seconds },
            10.hours to listOf(10.seconds, 30.seconds, 1.minutes, 2.minutes, 5.minutes, 10.minutes, 10.minutes),
        )
        table.forEach { (duration, steps) ->
            assertEquals(steps, held.map { ProgressiveSeek.step(it, duration) }, "duration $duration")
        }
        listOf(Duration.ZERO, 1.seconds, 3.minutes, 2.hours, 100.hours).forEach { duration ->
            listOf(Duration.ZERO, 999.milliseconds, 2.seconds, 10.hours).forEach { h ->
                val step = ProgressiveSeek.step(h, duration)
                assertTrue(step in 10.seconds..10.minutes, "$h/$duration → $step")
            }
        }
        assertEquals(10.seconds, ProgressiveSeek.step(5.seconds, Duration.ZERO))
    }

    /** AC-10: the pill is centred on the preview point and stays inside the bar at fractions 0, 0.5 and 1. */
    @Test
    fun progressiveSeekAc10SeekDeltaPlacement() {
        assertEquals(0f, seekDeltaX(1000f, 120f, 0f))
        assertEquals(440f, seekDeltaX(1000f, 120f, 0.5f))
        assertEquals(880f, seekDeltaX(1000f, 120f, 1f))
        assertEquals(880f, seekDeltaX(1000f, 120f, 1.5f))
        assertEquals(0f, seekDeltaX(100f, 120f, 0.5f), "a pill wider than the bar starts at its left edge")
    }

    /** AC-3: a 3 s hold moves only the preview (one step per tick after 400 ms), then one seekTo; playback goes on. */
    @Test
    fun progressiveSeekAc3HoldCommitsOnce() = test {
        val h = player()
        val before = h.controller.commands.size
        h.viewModel.seekPress(forward = true)
        assertEquals(SeekScrub(10.minutes, 10.minutes + 10.seconds, true, 10.seconds, holding = false), h.scrub())
        advance(ProgressiveSeek.HoldDelay - 1.milliseconds)
        assertFalse(assertNotNull(h.scrub()).holding)
        advance(1.milliseconds)
        assertTrue(assertNotNull(h.scrub()).holding)
        var ticks = 0
        while (ProgressiveSeek.HoldDelay + ProgressiveSeek.Tick * (ticks + 1) <= 3.seconds) {
            advance(ProgressiveSeek.Tick)
            ticks++
            assertEquals(expectedTarget(10.minutes + 10.seconds, ticks, 2.hours), h.scrub()?.target, "tick $ticks")
        }
        advance(3.seconds - ProgressiveSeek.HoldDelay - ProgressiveSeek.Tick * ticks)
        assertEquals(10, ticks)
        // 10 s press + 3 × 10 s + 4 × 30 s + 3 × 1 min.
        val target = 10.minutes + 340.seconds
        assertEquals(target, h.scrub()?.target)
        assertEquals(1.minutes, h.scrub()?.step)
        assertEquals(emptyList(), h.controller.commands.drop(before), "nothing sent while holding")
        h.viewModel.seekRelease()
        assertEquals(listOf("seekTo($target, User)"), h.controller.commands.drop(before))
        assertNull(h.scrub())
        assertTrue(h.controller.state.value.playWhenReady)
    }

    /** AC-4: one history Seek per gesture: a hold, a tap; none for a cancelled gesture. */
    @Test
    fun progressiveSeekAc4OneRecordingPerGesture() = test {
        val history = FakePlaybackHistory()
        val h = player(history = history)
        h.viewModel.seekPress(forward = true)
        advance(3.seconds)
        h.controller.advanceTo(10.minutes + 3.seconds) // playback went on while holding
        val target = assertNotNull(h.scrub()).target
        h.viewModel.seekRelease()
        assertEquals(listOf(PlaybackEvent.Seek(10.minutes + 3.seconds, target)), history.seeks())

        h.viewModel.seekPress(forward = false)
        advance(100.milliseconds)
        h.viewModel.seekRelease()
        assertEquals(PlaybackEvent.Seek(target, target - 10.seconds), history.seeks().last())
        assertEquals(2, history.seeks().size)
        assertEquals("seekBy(-10s)", h.seeks().last(), "a tap is today's single seekBy")

        h.viewModel.seekPress(forward = true)
        advance(2.seconds)
        h.viewModel.cancelScrub()
        h.viewModel.seekRelease()
        assertEquals(2, history.seeks().size, "a cancelled gesture records nothing")
        assertEquals(2, h.seeks().size)
    }

    /** AC-5: a hold stops at duration − 5 s and at 0; a hold back to the origin sends nothing. */
    @Test
    fun progressiveSeekAc5Clamping() = test {
        val h = player(duration = 3.minutes, position = 1.minutes)
        h.viewModel.seekPress(forward = true)
        advance(30.seconds)
        assertEquals(3.minutes - 5.seconds, h.scrub()?.target)
        h.viewModel.seekRelease()
        assertEquals("seekTo(2m 55s, User)", h.seeks().last())

        h.controller.advanceTo(30.seconds)
        h.viewModel.seekPress(forward = false)
        advance(30.seconds)
        assertEquals(Duration.ZERO, h.scrub()?.target)
        h.viewModel.seekRelease()
        assertEquals("seekTo(0s, User)", h.seeks().last())

        val count = h.seeks().size
        h.viewModel.seekPress(forward = false)
        advance(2.seconds)
        assertEquals(Duration.ZERO, h.scrub()?.target)
        h.viewModel.seekRelease()
        assertEquals(count, h.seeks().size, "back at the origin: nothing sent")
    }

    /** AC-6: Left pressed during a Right hold continues from the preview with the step reset; one seekTo. */
    @Test
    fun progressiveSeekAc6DirectionChange() = test {
        val h = player()
        h.viewModel.seekPress(forward = true)
        advance(2.seconds)
        val turn = assertNotNull(h.scrub()).target
        assertEquals(30.seconds, h.scrub()?.step)
        h.viewModel.seekPress(forward = false)
        assertEquals(SeekScrub(10.minutes, turn - 10.seconds, false, 10.seconds, holding = false), h.scrub())
        advance(ProgressiveSeek.HoldDelay + ProgressiveSeek.Tick)
        assertEquals(10.seconds, h.scrub()?.step, "the step starts again at 10 s")
        advance(1.seconds - ProgressiveSeek.HoldDelay - ProgressiveSeek.Tick)
        val target = expectedTarget(turn - 10.seconds, 2, 2.hours, sign = -1)
        assertEquals(target, h.scrub()?.target)
        assertEquals(emptyList(), h.seeks())
        h.viewModel.seekRelease() // Left up
        assertEquals(listOf("seekTo($target, User)"), h.seeks())
        h.viewModel.seekRelease() // Right up: the gesture is over
        assertEquals(1, h.seeks().size)
    }

    /** AC-7 (VM): remote commands, route stop, ItemEnded and an error cancel; Play/Pause after a commit. */
    @Test
    fun progressiveSeekAc7Interruptions() = test {
        val hub = FakeRemotePlaybackHub()
        val h = player(remote = hub)
        h.viewModel.setRemoteTargetActive(true)
        val target = assertNotNull(hub.target.value)

        h.viewModel.seekPress(forward = true)
        advance(2.seconds)
        val before = h.controller.commands.size
        target.seekTo(30.seconds)
        assertNull(h.scrub())
        assertEquals(listOf("seekTo(30s, User)"), h.controller.commands.drop(before), "the remote's target wins")

        h.viewModel.seekPress(forward = true)
        advance(2.seconds)
        target.pause()
        assertNull(h.scrub())
        target.play()
        h.viewModel.seekPress(forward = true)
        advance(2.seconds)
        target.stop()
        assertNull(h.scrub())
        assertEquals(1, h.seeks().size)

        val g = player()
        g.viewModel.seekPress(forward = true)
        advance(2.seconds)
        g.viewModel.setRemoteTargetActive(false)
        assertNull(g.scrub(), "route stop")
        g.viewModel.seekPress(forward = true)
        advance(2.seconds)
        g.controller.fail(PlayerError.Network("offline"))
        assertNull(g.scrub(), "error")
        advance(5.seconds)
        assertNull(g.scrub(), "no tick restarts it")
        assertEquals(emptyList(), g.seeks())

        val e = player()
        e.viewModel.seekPress(forward = true)
        advance(2.seconds)
        e.controller.finish()
        runCurrent()
        assertNull(e.scrub(), "ItemEnded")
        assertEquals(emptyList(), e.seeks())
    }

    /** AC-8 (VM): a live item (and an unknown duration) seeks ±10 s at once and starts no scrub. */
    @Test
    fun progressiveSeekAc8LiveSeeksAtOnce() = test {
        val source = PlayerTestData.source().apply {
            videoDetailsResult = AppResult.Success(
                PlayerTestData.details.copy(video = PlayerTestData.video.copy(isLive = true, duration = null)),
            )
            val live = PlayerFixtures.liveItem(PlayerTestData.videoId).streams.copy(isLive = true)
            streamsResult = AppResult.Success(live)
        }
        val h = PlayerHarness(source = source).also { harnesses += it }
        h.controller.becomeReady()
        h.viewModel.seekPress(forward = true)
        assertNull(h.scrub())
        advance(2.seconds)
        h.viewModel.seekRelease()
        assertEquals(listOf("seekBy(10s)"), h.seeks())

        val unknown = player()
        unknown.controller.setDuration(null)
        unknown.viewModel.seekPress(forward = false)
        assertNull(unknown.scrub())
        assertEquals(listOf("seekBy(-10s)"), unknown.seeks())
    }

    /** The auto-hide timer is held while a gesture is active (§3.4) and restarts when it ends. */
    @Test
    fun progressiveSeekAc9OverlayStaysWhileScrubbing() = test {
        val h = player()
        h.viewModel.onUserActivity()
        h.viewModel.seekPress(forward = true)
        advance(PlayerViewModel.OverlayTimeout + 1.seconds)
        assertTrue(h.viewModel.state.value.overlayVisible)
        h.viewModel.seekRelease()
        advance(PlayerViewModel.OverlayTimeout - 1.milliseconds)
        assertTrue(h.viewModel.state.value.overlayVisible)
        advance(2.milliseconds)
        assertFalse(h.viewModel.state.value.overlayVisible)
    }
}
