@file:Suppress("MagicNumber") // test fixtures/expectations

package tv.telvy.player.testing

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import tv.telvy.player.api.AudioPreference
import tv.telvy.player.api.AvailableTracks
import tv.telvy.player.api.CodecPreference
import tv.telvy.player.api.PlaybackItem
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.PlayerEvent
import tv.telvy.player.api.PlayerState
import tv.telvy.player.api.SeekReason
import tv.telvy.player.api.SubtitlePreference
import tv.telvy.player.api.VideoQualityPreference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Engine-agnostic behaviour checks (player-api spec AC-17…AC-23, AC-38); subclassed by the FakePlayerController
 * tests, player-media3 and player-mpv.
 *
 * Every test runs in [runPlayerTest] on [testScheduler]. Engines whose playback runs in real time override
 * [runPlayerTest], [awaitReady] and [advancePlayback]; AC-19 measures update intervals on [testScheduler].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions")
public abstract class PlayerControllerContract {
    /** Virtual time shared by the test body and controllers that support it. A fresh one per test. */
    protected val testScheduler: TestCoroutineScheduler = TestCoroutineScheduler()

    protected abstract fun createController(): PlayerController

    /**
     * Engine-specific local/fixture media of at least 10 s with a known duration, with at least two playable codecs,
     * two qualities per codec, two audio tracks and one subtitle (AC-21 switches between them).
     */
    protected abstract fun playableItem(): PlaybackItem

    /**
     * Item with [PlaybackItem.headers] whose stream URLs are on one host and whose `en` manual subtitle is on another;
     * loaded with `SubtitlePreference.Language("en")`.
     */
    protected abstract fun itemWithRequestHeaders(): PlaybackItem

    /** Media requests the engine issued so far (URL + headers sent), including redirects. */
    protected abstract fun recordedRequests(controller: PlayerController): List<RecordedRequest>

    /** Makes the loaded engine fail (e.g. a network error) so that it enters [PlaybackStatus.Error]. */
    protected abstract suspend fun induceFailure(controller: PlayerController)

    protected open fun preferences(): PlaybackPreferences = PlaybackPreferences(allowSoftwareDecoding = true)

    protected open fun runPlayerTest(body: suspend TestScope.() -> Unit): TestResult =
        runTest(StandardTestDispatcher(testScheduler)) { body() }

    protected open suspend fun awaitReady(controller: PlayerController) {
        controller.state.first { it.status == PlaybackStatus.Ready }
    }

    protected open suspend fun advancePlayback(controller: PlayerController, by: Duration) {
        delay(by)
    }

    /** Clock for AC-19 update intervals: virtual time by default; real-time engines return a monotonic clock. */
    protected open fun now(): Duration = testScheduler.currentTime.milliseconds

    private suspend fun loadReady(
        controller: PlayerController,
        prefs: PlaybackPreferences = preferences(),
        playWhenReady: Boolean = false,
        item: PlaybackItem = playableItem(),
    ) {
        controller.load(item, prefs, playWhenReady = playWhenReady)
        awaitReady(controller)
    }

    private fun TestScope.collectEvents(controller: PlayerController): List<PlayerEvent> {
        val events = mutableListOf<PlayerEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.toList(events) }
        return events
    }

    private suspend fun knownDuration(controller: PlayerController): Duration =
        controller.progress.first { it.duration != null }.duration!!

    @Test
    public fun ac17InitialStateIsIdle(): TestResult = runPlayerTest {
        val controller = createController()
        val state = controller.state.value
        assertEquals(PlaybackStatus.Idle, state.status)
        assertNull(state.videoId)
        assertEquals(1f, state.speed)
        assertEquals(1f, state.volume)
        assertFalse(state.isPlaying)
        controller.release()
    }

    @Test
    public fun ac17LoadMovesThroughLoadingToReady(): TestResult = runPlayerTest {
        val controller = createController()
        val item = playableItem()
        controller.load(item, preferences(), playWhenReady = false)
        val pending = setOf(PlaybackStatus.Loading, PlaybackStatus.Buffering, PlaybackStatus.Ready)
        assertTrue(controller.state.value.status in pending)
        assertEquals(item.videoId, controller.state.value.videoId)
        awaitReady(controller)
        assertEquals(PlaybackStatus.Ready, controller.state.value.status)
        controller.release()
    }

    @Test
    public fun ac17PlayAndPauseTogglePlayWhenReady(): TestResult = runPlayerTest {
        val controller = createController()
        loadReady(controller)
        assertFalse(controller.state.value.isPlaying)
        controller.play()
        assertTrue(controller.state.value.playWhenReady)
        assertTrue(controller.state.value.isPlaying)
        controller.pause()
        assertFalse(controller.state.value.playWhenReady)
        assertFalse(controller.state.value.isPlaying)
        controller.release()
    }

    @Test
    public fun ac17ReachingTheEndEntersEndedAndEmitsItemEnded(): TestResult = runPlayerTest {
        val controller = createController()
        val events = collectEvents(controller)
        val item = playableItem()
        loadReady(controller, item = item)
        controller.seekTo(knownDuration(controller) - 1.seconds)
        controller.play()
        advancePlayback(controller, 2.seconds)
        assertEquals(PlaybackStatus.Ended, controller.state.value.status)
        assertTrue(PlayerEvent.ItemEnded(item.videoId) in events, events.toString())
        // load after Ended works
        loadReady(controller)
        assertEquals(PlaybackStatus.Ready, controller.state.value.status)
        controller.release()
    }

    @Test
    public fun ac17StopReturnsToIdleWithoutItem(): TestResult = runPlayerTest {
        val controller = createController()
        loadReady(controller)
        controller.stop()
        assertEquals(PlaybackStatus.Idle, controller.state.value.status)
        assertNull(controller.state.value.videoId)
        controller.release()
    }

    @Test
    public fun ac17FailureEntersErrorAndLoadRecovers(): TestResult = runPlayerTest {
        val controller = createController()
        loadReady(controller)
        induceFailure(controller)
        assertEquals(PlaybackStatus.Error, controller.state.value.status)
        assertNotNull(controller.state.value.error)
        loadReady(controller)
        assertEquals(PlaybackStatus.Ready, controller.state.value.status)
        assertNull(controller.state.value.error)
        controller.release()
    }

    @Test
    public fun ac18SeekClampsUpdatesProgressAndEmitsDiscontinuity(): TestResult = runPlayerTest {
        val controller = createController()
        val events = collectEvents(controller)
        loadReady(controller)
        val duration = knownDuration(controller)

        controller.seekTo(5.seconds)
        assertEquals(5.seconds, controller.progress.value.position)
        controller.seekTo((-3).seconds, SeekReason.SegmentSkip)
        assertEquals(Duration.ZERO, controller.progress.value.position)
        controller.seekTo(duration + 10.seconds)
        assertEquals(duration, controller.progress.value.position)
        controller.seekTo(4.seconds)
        controller.seekBy(2.seconds)
        assertEquals(6.seconds, controller.progress.value.position)
        controller.seekBy((-60).seconds)
        assertEquals(Duration.ZERO, controller.progress.value.position)

        val discontinuities = events.filterIsInstance<PlayerEvent.PositionDiscontinuity>()
        assertEquals(
            listOf(
                PlayerEvent.PositionDiscontinuity(Duration.ZERO, 5.seconds, SeekReason.User),
                PlayerEvent.PositionDiscontinuity(5.seconds, Duration.ZERO, SeekReason.SegmentSkip),
                PlayerEvent.PositionDiscontinuity(Duration.ZERO, duration, SeekReason.User),
                PlayerEvent.PositionDiscontinuity(duration, 4.seconds, SeekReason.User),
                PlayerEvent.PositionDiscontinuity(4.seconds, 6.seconds, SeekReason.User),
                PlayerEvent.PositionDiscontinuity(6.seconds, Duration.ZERO, SeekReason.User),
            ),
            discontinuities,
        )
        controller.release()
    }

    @Test
    public fun ac19ProgressAdvancesMonotonicallyAtLeastEvery500ms(): TestResult = runPlayerTest {
        val controller = createController()
        val events = collectEvents(controller)
        loadReady(controller)
        val updates = mutableListOf<Pair<Duration, Duration>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.progress.collect { updates += now() to it.position }
        }
        val start = now()
        controller.play()
        advancePlayback(controller, 3.seconds)
        val end = now()
        controller.pause()
        job.cancel()

        val playing = updates.filter { it.first >= start && it.first <= end }
        val positions = playing.map { it.second }
        assertEquals(positions.sorted(), positions, "position must not go backwards")
        assertTrue(positions.last() - positions.first() >= 2.seconds, positions.toString())
        // Bounded from play() to the first update, between updates, and from the last update to the end.
        val times = listOf(start) + playing.map { it.first } + end
        val gaps = times.zipWithNext { a, b -> b - a }
        assertTrue(gaps.all { it <= 500.milliseconds }, "update gaps: $gaps")
        assertTrue(events.none { it is PlayerEvent.PositionDiscontinuity }, events.toString())
        controller.release()
    }

    @Test
    public fun ac20SpeedAndVolumeAreValidated(): TestResult = runPlayerTest {
        val controller = createController()
        loadReady(controller)
        controller.setSpeed(0.25f)
        assertEquals(0.25f, controller.state.value.speed)
        controller.setSpeed(4.0f)
        assertEquals(4.0f, controller.state.value.speed)
        listOf(0.24f, 4.01f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY).forEach {
            assertFailsWith<IllegalArgumentException>("speed $it") { controller.setSpeed(it) }
        }
        assertEquals(4.0f, controller.state.value.speed)
        controller.setVolume(0f)
        assertEquals(0f, controller.state.value.volume)
        controller.setVolume(1f)
        assertEquals(1f, controller.state.value.volume)
        controller.setVolume(0.5f)
        assertEquals(0.5f, controller.state.value.volume)
        listOf(-0.01f, 1.01f, Float.NaN).forEach {
            assertFailsWith<IllegalArgumentException>("volume $it") { controller.setVolume(it) }
        }
        assertEquals(0.5f, controller.state.value.volume)
        controller.release()
    }

    @Test
    public fun ac21TrackChangesReselectKeepPlaybackAndUpdateState(): TestResult = runPlayerTest {
        val controller = createController()
        loadReady(controller, playWhenReady = true)
        controller.seekTo(3.seconds)
        var expected = preferences()

        suspend fun change(
            update: (PlaybackPreferences) -> PlaybackPreferences,
            command: () -> Unit,
            rendered: (PlayerState) -> Boolean,
        ) {
            val before = controller.progress.value.position
            expected = update(expected)
            command()
            // Proves StreamSelector re-ran: what the engine renders follows the new preference.
            val state = controller.state.first(rendered)
            assertEquals(expected, state.preferences)
            assertNotEquals(AvailableTracks.Empty, state.tracks)
            assertTrue(state.playWhenReady)
            val drift = controller.progress.value.position - before
            assertTrue(drift.absoluteValue <= 1.seconds, "position moved by $drift")
        }

        val initial = assertNotNull(controller.state.value.current, "current format once ready")
        val codec = controller.state.value.tracks.codecs.first { it != initial.codec }
        val codecPreference = CodecPreference.Prefer(codec)
        change({ it.copy(codec = codecPreference) }, { controller.setCodecPreference(codecPreference) }) {
            it.current?.codec == codec
        }

        val height = controller.state.value.current?.height
        val quality = controller.state.value.tracks.qualities.first { it.height != height }
        val fixed = VideoQualityPreference.Fixed(quality)
        change({ it.copy(quality = fixed) }, { controller.setVideoQuality(fixed) }) {
            it.current?.height == quality.height
        }

        val currentAudio = controller.state.value.current?.audioTrack
        val audioTrack = controller.state.value.tracks.audioTracks.first { it.id != currentAudio }
        val audio = AudioPreference.Track(audioTrack.id)
        change({ it.copy(audio = audio) }, { controller.setAudio(audio) }) { it.current?.audioTrack == audioTrack.id }

        val subtitle = controller.state.value.tracks.subtitles.first()
        val subtitles = SubtitlePreference.Track(subtitle.id)
        change({ it.copy(subtitles = subtitles) }, { controller.setSubtitles(subtitles) }) {
            it.current?.subtitle == subtitle.id
        }
        controller.release()
    }

    @Test
    public fun ac22LoadAppliesSpeedStartPositionAndPlayWhenReady(): TestResult = runPlayerTest {
        val controller = createController()
        val prefs = preferences().copy(speed = 1.5f)
        controller.load(playableItem(), prefs, startPosition = 4.seconds, playWhenReady = false)
        awaitReady(controller)
        val state = controller.state.value
        assertEquals(prefs, state.preferences)
        assertEquals(1.5f, state.speed)
        assertFalse(state.playWhenReady)
        val drift = controller.progress.value.position - 4.seconds
        assertTrue(drift.absoluteValue <= 500.milliseconds, "start position off by $drift")
        controller.release()
    }

    @Test
    public fun ac23CommandsAfterReleaseThrowAndReleaseIsIdempotent(): TestResult = runPlayerTest {
        val controller = createController()
        loadReady(controller)
        controller.release()
        // release() passes through Idle without an item (AutoFrameRate relies on it).
        assertEquals(PlaybackStatus.Idle, controller.state.value.status)
        assertNull(controller.state.value.videoId)
        controller.release()
        val commands: List<() -> Unit> = listOf(
            { controller.load(playableItem(), preferences()) },
            { controller.play() },
            { controller.pause() },
            { controller.seekTo(1.seconds) },
            { controller.seekBy(1.seconds) },
            { controller.stop() },
            { controller.setSpeed(1f) },
            { controller.setVolume(1f) },
            { controller.setVideoQuality(VideoQualityPreference.Auto()) },
            { controller.setCodecPreference(CodecPreference.Auto) },
            { controller.setAudio(AudioPreference.Default) },
            { controller.setSubtitles(SubtitlePreference.Off) },
        )
        commands.forEachIndexed { i, command -> assertFailsWith<IllegalStateException>("command #$i") { command() } }
    }

    @Test
    public fun ac38RequestHeadersGoOnlyToTheStreamHost(): TestResult = runPlayerTest {
        val controller = createController()
        val item = itemWithRequestHeaders()
        assertTrue(item.headers.isNotEmpty(), "fixture must carry headers")
        val prefs = preferences().copy(subtitles = SubtitlePreference.Language("en"))
        loadReady(controller, prefs = prefs, item = item)
        val streamUrls = item.streams.video.map { it.url } + item.streams.audio.map { it.url } +
            listOfNotNull(item.streams.hlsUrl, item.streams.dashUrl)
        val streamHosts = streamUrls.map(::hostOf).toSet()
        val requests = recordedRequests(controller)
        val (own, foreign) = requests.partition { hostOf(it.url) in streamHosts }
        assertTrue(own.isNotEmpty(), "expected requests to the stream host")
        assertTrue(foreign.isNotEmpty(), "expected a subtitle request to another host")
        own.forEach { request ->
            item.headers.forEach { (name, value) ->
                assertEquals(value, request.headers.entries.firstOrNull { it.key.equals(name, true) }?.value, name)
            }
        }
        // Engines may send their own User-Agent everywhere; the item's header values must not leave the stream host.
        foreign.forEach { request ->
            val leaked = item.headers.filter { (name, value) ->
                request.headers.any { it.key.equals(name, true) && it.value == value }
            }.keys
            assertTrue(leaked.isEmpty(), "headers $leaked sent to a foreign host")
        }
        controller.release()
    }

    private fun hostOf(url: String): String =
        url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore(':').lowercase()
}
