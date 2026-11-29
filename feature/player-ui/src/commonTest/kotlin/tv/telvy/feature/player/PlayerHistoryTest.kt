@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.model.Segment
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.data.youtube.api.PlaybackHistory
import tv.telvy.data.youtube.api.PlaybackRecording
import tv.telvy.data.youtube.api.PlaybackSubject
import tv.telvy.data.youtube.testing.FakePlaybackHistory
import tv.telvy.data.youtube.testing.PlaybackEvent
import tv.telvy.player.api.PlayerError
import tv.telvy.player.api.SegmentAction
import tv.telvy.player.testing.FakeSegmentProvider
import tv.telvy.player.testing.PlayerFixtures
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** library §3.7 (PR-L2): resume and history recording in the player. Test names carry the library AC numbers. */
class PlayerHistoryTest {
    private val sink = RecordingLogSink()
    private val previousSink = Log.sink
    private val previousLevel = Log.minLevel
    private val id = PlayerTestData.videoId

    @BeforeTest
    fun setUp() {
        Log.sink = sink
        Log.minLevel = LogLevel.Verbose
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        Log.sink = previousSink
        Log.minLevel = previousLevel
    }

    private fun test(block: suspend TestScope.() -> Unit) = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        block()
    }

    private fun loads(h: PlayerHarness): Int = h.controller.commands.count { it.startsWith("load(") }

    /** library AC-28: a resume position from history is the start of the one load and becomes resumedFrom. */
    @Test
    fun libraryAc28ResumesFromHistory() = test {
        val history = FakePlaybackHistory(resume = mapOf(id to 125.seconds))
        val h = PlayerHarness(history = history)
        assertEquals(listOf(id), history.resumeLookups)
        assertEquals(1, loads(h))
        assertEquals(125.seconds, h.controller.progress.value.position)
        assertEquals(125.seconds, h.viewModel.state.value.resumedFrom)
    }

    /** library AC-28: a start position from the route is used as is, without a lookup. */
    @Test
    fun libraryAc28RouteStartPositionSkipsLookup() = test {
        val history = FakePlaybackHistory(resume = mapOf(id to 125.seconds))
        val h = PlayerHarness(history = history, startPosition = 30.seconds)
        assertTrue(history.resumeLookups.isEmpty())
        assertEquals(1, loads(h))
        assertEquals(30.seconds, h.controller.progress.value.position)
        assertNull(h.viewModel.state.value.resumedFrom)
    }

    /** library AC-28: a live item has no lookup and starts at 0. */
    @Test
    fun libraryAc28LiveItemSkipsLookup() = test {
        val history = FakePlaybackHistory(resume = mapOf(id to 125.seconds))
        val source = PlayerTestData.source().apply {
            videoDetailsResult = AppResult.Success(
                PlayerTestData.details.copy(video = PlayerTestData.video.copy(isLive = true, duration = null)),
            )
            streamsResult = AppResult.Success(PlayerFixtures.liveItem(id).streams.copy(isLive = true))
        }
        val h = PlayerHarness(source = source, history = history)
        assertTrue(history.resumeLookups.isEmpty())
        assertEquals(1, loads(h))
        assertEquals(Duration.ZERO, h.controller.progress.value.position)
        assertNull(h.viewModel.state.value.resumedFrom)
        assertTrue((history.events.first() as PlaybackEvent.Started).subject.isLive)
    }

    /** library AC-29: a lookup that never answers delays the load by ResumeLookupTimeout only; None loads at once. */
    @Test
    fun libraryAc29NeverAnsweringLookupDoesNotBlockPlayback() = test {
        val hanging = object : PlaybackHistory {
            override suspend fun resumePosition(video: VideoId, duration: Duration?): Duration? = awaitCancellation()

            override fun startRecording(subject: PlaybackSubject): PlaybackRecording = PlaybackRecording.None
        }
        val h = PlayerHarness(history = hanging)
        advanceTimeBy(PlaybackHistory.ResumeLookupTimeout - 1.milliseconds)
        assertEquals(0, loads(h))
        advanceTimeBy(2.milliseconds)
        assertEquals(1, loads(h))
        assertEquals(Duration.ZERO, h.controller.progress.value.position)
        assertNull(h.viewModel.state.value.resumedFrom)

        val immediate = PlayerHarness(history = PlaybackHistory.None)
        assertEquals(1, loads(immediate))
        assertEquals(Duration.ZERO, immediate.controller.progress.value.position)
    }

    /** library AC-30: one Started with the details, throttled progress, one Seek per seek command, Finish at the end. */
    @Test
    fun libraryAc30RecordsThePlayback() = test {
        val prompt = Segment(40.seconds, 50.seconds, SegmentCategory.Sponsor)
        val segments = FakeSegmentSource(
            FakeSegmentProvider(mapOf(id to listOf(prompt))),
            mapOf(SegmentCategory.Sponsor to SegmentAction.Ask),
        )
        val history = FakePlaybackHistory()
        val h = PlayerHarness(history = history, segments = segments)
        val video = PlayerTestData.video
        assertEquals(
            PlaybackEvent.Started(PlaybackSubject(id, video.title, video.channel, video.duration, isLive = false)),
            history.events.first(),
        )
        h.controller.becomeReady()
        var position = Duration.ZERO
        while (position < 5.seconds) {
            position += 250.milliseconds
            h.controller.advanceTo(position)
        }
        val progress = history.events.filterIsInstance<PlaybackEvent.Progress>()
        assertEquals(PlaybackEvent.Progress(Duration.ZERO, isPlaying = true), progress.first())
        assertEquals(6, progress.size, "at most one per second: $progress")
        progress.zipWithNext().forEach { (a, b) -> assertTrue(b.position - a.position >= 1.seconds, "$a → $b") }

        fun seeks() = history.events.filterIsInstance<PlaybackEvent.Seek>()
        h.viewModel.seekBy(10.seconds)
        assertEquals(PlaybackEvent.Seek(5.seconds, 15.seconds), seeks().last())
        h.viewModel.seekTo(35.seconds)
        assertEquals(PlaybackEvent.Seek(15.seconds, 35.seconds), seeks().last())
        h.controller.advanceTo(43.seconds)
        assertEquals(prompt, h.viewModel.state.value.segmentPrompt)
        h.viewModel.skipSegment()
        assertEquals(PlaybackEvent.Seek(43.seconds, 50.seconds), seeks().last())
        h.viewModel.startOver()
        assertEquals(PlaybackEvent.Seek(50.seconds, Duration.ZERO), seeks().last())
        assertEquals(4, seeks().size)

        h.controller.finish()
        assertEquals(PlaybackEvent.Finish(10.minutes), history.events.last())
        h.clear()
        assertEquals(1, history.events.count { it is PlaybackEvent.Finish })
        assertEquals(1, history.events.count { it is PlaybackEvent.Started })
    }

    /** library AC-30: a pause is forwarded at once; clearing mid-playback finishes at the last position. */
    @Test
    fun libraryAc30PauseAndClearMidPlayback() = test {
        val history = FakePlaybackHistory()
        val h = PlayerHarness(history = history)
        h.controller.becomeReady()
        h.controller.advanceTo(20.seconds)
        h.viewModel.togglePlayPause()
        assertEquals(PlaybackEvent.Progress(20.seconds, isPlaying = false), history.events.last())
        h.controller.advanceTo(20.seconds + 300.milliseconds)
        h.clear()
        assertEquals(PlaybackEvent.Finish(20.seconds + 300.milliseconds), history.events.last())
    }

    /** library AC-30: a SourceExpired reload keeps the recording (no second Started). */
    @Test
    fun libraryAc30SourceExpiredKeepsTheRecording() = test {
        val history = FakePlaybackHistory()
        val h = PlayerHarness(history = history)
        h.controller.becomeReady()
        h.controller.advanceTo(42.seconds)
        h.controller.fail(PlayerError.SourceExpired("403"))
        assertEquals(1, h.source.refreshCount())
        assertEquals(2, loads(h))
        assertEquals(1, history.events.count { it is PlaybackEvent.Started })
    }

    /** library AC-31 (VM): startOver seeks to 0 and clears resumedFrom. */
    @Test
    fun libraryAc31StartOverClearsResume() = test {
        val h = PlayerHarness(history = FakePlaybackHistory(resume = mapOf(id to 125.seconds)))
        h.controller.becomeReady()
        h.viewModel.startOver()
        assertEquals("seekTo(0s, User)", h.controller.commands.last())
        assertNull(h.viewModel.state.value.resumedFrom)
    }
}
