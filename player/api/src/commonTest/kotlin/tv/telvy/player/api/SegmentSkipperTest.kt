package tv.telvy.player.api

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.core.model.Segment
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.model.VideoId
import tv.telvy.player.testing.FakePlayerController
import tv.telvy.player.testing.FakeSegmentProvider
import tv.telvy.player.testing.PlayerFixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SegmentSkipperTest {
    private val sponsor = Segment(10.seconds, 20.seconds, SegmentCategory.Sponsor)
    private val intro = Segment(30.seconds, 40.seconds, SegmentCategory.Intro)
    private val outro = Segment(50.seconds, 60.seconds, SegmentCategory.Outro)

    private inner class Setup(
        scope: TestScope,
        segments: List<Segment> = listOf(sponsor, intro, outro),
        actions: Map<SegmentCategory, SegmentAction> = mapOf(
            SegmentCategory.Sponsor to SegmentAction.Skip,
            SegmentCategory.Intro to SegmentAction.Ask,
            SegmentCategory.Outro to SegmentAction.Show,
        ),
    ) {
        val player = FakePlayerController()
        val provider = FakeSegmentProvider(mapOf(PlayerFixtures.videoId to segments))
        val actions = MutableStateFlow(actions)
        val skipper = SegmentSkipper(player, provider, this.actions, scope.backgroundScope)
        val events = mutableListOf<SegmentEvent>()
        val playerEvents = mutableListOf<PlayerEvent>()

        init {
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
                skipper.events.toList(events)
            }
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
                player.events.toList(playerEvents)
            }
        }

        fun load(item: PlaybackItem = PlayerFixtures.vodItem()) {
            player.load(item, PlayerFixtures.preferences)
            player.becomeReady()
        }

        val skipSeeks: List<PlayerEvent.PositionDiscontinuity>
            get() = playerEvents.filterIsInstance<PlayerEvent.PositionDiscontinuity>()
                .filter { it.reason == SeekReason.SegmentSkip }
    }

    private fun TestScope.playTo(setup: Setup, position: Duration) {
        setup.player.advanceTo(position)
        runCurrent()
    }

    @Test
    fun ac29ProviderCalledOncePerItemFailuresIgnoredShortAndOffSegmentsExcluded() = runTest {
        val short = Segment(70.seconds, 70.seconds + 900.milliseconds, SegmentCategory.Sponsor)
        val filler = Segment(80.seconds, 90.seconds, SegmentCategory.Filler)
        val setup = Setup(this, listOf(sponsor, intro, outro, short, filler))
        setup.load()
        runCurrent()
        setup.player.becomeReady()
        setup.player.pause()
        setup.player.play()
        runCurrent()
        assertEquals(listOf(PlayerFixtures.videoId), setup.provider.calls)
        assertEquals(listOf(sponsor, intro, outro), setup.skipper.segments.value)

        val failing = Setup(this)
        failing.provider.failure = IllegalStateException("boom")
        failing.load()
        runCurrent()
        assertEquals(emptyList(), failing.skipper.segments.value)
        playTo(failing, 15.seconds)
        assertEquals(PlaybackStatus.Ready, failing.player.state.value.status)
        assertEquals(15.seconds, failing.player.progress.value.position)
        assertTrue(failing.events.isEmpty())
    }

    @Test
    fun ac30SkipSeeksToEndOnceWhenEnteredByPlayback() = runTest {
        val setup = Setup(this)
        setup.load()
        runCurrent()
        playTo(setup, 9.seconds)
        playTo(setup, 10.seconds)
        assertEquals(listOf<SegmentEvent>(SegmentEvent.Skipped(sponsor)), setup.events)
        assertEquals(20.seconds, setup.player.progress.value.position)
        val expectedSeek = PlayerEvent.PositionDiscontinuity(10.seconds, 20.seconds, SeekReason.SegmentSkip)
        assertEquals(listOf(expectedSeek), setup.skipSeeks)

        // End clamped to the duration.
        val tail = Setup(this, listOf(Segment(5.seconds, 2.seconds * 60, SegmentCategory.Sponsor)))
        tail.load()
        tail.player.setDuration(100.seconds)
        runCurrent()
        playTo(tail, 6.seconds)
        assertEquals(100.seconds, tail.player.progress.value.position)

        // Paused: no skip.
        val paused = Setup(this)
        paused.load()
        paused.player.pause()
        runCurrent()
        playTo(paused, 12.seconds)
        assertTrue(paused.events.isEmpty())
    }

    @Test
    fun ac31UserSeekIntoSegmentSuppressesUntilLeft() = runTest {
        val setup = Setup(this)
        setup.load()
        runCurrent()
        setup.player.seekTo(12.seconds)
        runCurrent()
        playTo(setup, 13.seconds)
        playTo(setup, 15.seconds)
        assertTrue(setup.events.isEmpty())
        assertEquals(15.seconds, setup.player.progress.value.position)
        // Seek before it, play into it again → skip.
        setup.player.seekTo(5.seconds)
        runCurrent()
        playTo(setup, 10.5.seconds)
        assertEquals(listOf<SegmentEvent>(SegmentEvent.Skipped(sponsor)), setup.events)
        assertEquals(20.seconds, setup.player.progress.value.position)
    }

    @Test
    fun ac32AskPromptsOnceShowIsSilentAndSkipSeeks() = runTest {
        val setup = Setup(this)
        setup.load()
        runCurrent()
        setup.player.seekTo(29.seconds)
        runCurrent()
        playTo(setup, 30.seconds)
        playTo(setup, 31.seconds)
        playTo(setup, 32.seconds)
        assertEquals(listOf<SegmentEvent>(SegmentEvent.Prompt(intro)), setup.events)
        assertEquals(32.seconds, setup.player.progress.value.position)
        setup.skipper.skip(intro)
        runCurrent()
        assertEquals(40.seconds, setup.player.progress.value.position)
        setup.player.seekTo(49.seconds)
        runCurrent()
        playTo(setup, 50.seconds)
        playTo(setup, 55.seconds)
        assertEquals(1, setup.events.size)
        assertEquals(55.seconds, setup.player.progress.value.position)
    }

    @Test
    fun ac33OverlappingAndAdjacentSegmentsAreSkippedInOneSeek() = runTest {
        val a = Segment(10.seconds, 20.seconds, SegmentCategory.Sponsor)
        val b = Segment(15.seconds, 25.seconds, SegmentCategory.SelfPromo)
        val c = Segment(25.4.seconds, 35.seconds, SegmentCategory.Sponsor)
        val setup = Setup(
            this,
            listOf(c, a, b),
            mapOf(SegmentCategory.Sponsor to SegmentAction.Skip, SegmentCategory.SelfPromo to SegmentAction.Skip),
        )
        setup.load()
        runCurrent()
        playTo(setup, 11.seconds)
        assertEquals(35.seconds, setup.player.progress.value.position)
        assertEquals(1, setup.skipSeeks.size)
        val merged = Segment(10.seconds, 35.seconds, SegmentCategory.Sponsor)
        assertEquals(listOf<SegmentEvent>(SegmentEvent.Skipped(merged)), setup.events)
    }

    @Test
    fun ac34ActionChangesApplyToNextEntryNewItemResetsAndLiveIsIgnored() = runTest {
        val setup = Setup(this)
        setup.load()
        runCurrent()
        setup.actions.value = setup.actions.value + (SegmentCategory.Sponsor to SegmentAction.Off)
        runCurrent()
        assertEquals(listOf(intro, outro), setup.skipper.segments.value)
        playTo(setup, 12.seconds)
        assertTrue(setup.events.isEmpty())
        setup.actions.value = setup.actions.value + (SegmentCategory.Sponsor to SegmentAction.Skip)
        runCurrent()
        setup.player.seekTo(5.seconds)
        runCurrent()
        playTo(setup, 10.seconds)
        assertEquals(listOf<SegmentEvent>(SegmentEvent.Skipped(sponsor)), setup.events)

        // New item: segments and suppression reset; provider called for it.
        val other = VideoId("jNQXAC9IVRw")
        setup.provider.segments = setup.provider.segments + (other to listOf(intro))
        setup.player.seekTo(35.seconds) // user seek suppressing intro on the first item
        runCurrent()
        setup.load(PlayerFixtures.vodItem(PlayerFixtures.streamInfo(videoId = other)))
        runCurrent()
        assertEquals(listOf(PlayerFixtures.videoId, other), setup.provider.calls)
        assertEquals(listOf(intro), setup.skipper.segments.value)
        playTo(setup, 31.seconds)
        assertEquals(SegmentEvent.Prompt(intro), setup.events.last())

        // Live: ignored.
        setup.load(PlayerFixtures.liveItem(other))
        runCurrent()
        assertEquals(listOf(PlayerFixtures.videoId, other), setup.provider.calls)
        assertEquals(emptyList(), setup.skipper.segments.value)
        setup.skipper.close()
    }
}
