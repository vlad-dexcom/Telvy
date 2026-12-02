@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.remote.sender

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.DiscoveryState
import tv.telvy.data.remote.api.sender.SavedScreenId
import tv.telvy.data.remote.api.sender.ScreenInfo
import tv.telvy.data.remote.api.sender.ScreenKind
import tv.telvy.data.remote.api.sender.SenderCommand
import tv.telvy.data.remote.api.sender.SenderError
import tv.telvy.data.remote.api.sender.SenderQueue
import tv.telvy.data.remote.api.sender.SenderResult
import tv.telvy.data.remote.api.sender.SenderState
import tv.telvy.data.remote.api.sender.TakeBackResult
import tv.telvy.data.remote.api.sender.TvAfterTakeBack
import tv.telvy.data.remote.api.sender.TvPlayState
import tv.telvy.data.remote.api.sender.TvPlayback
import tv.telvy.data.remote.testing.FakeRemoteSender
import tv.telvy.data.youtube.api.VideoDetails
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

internal val SenderTv = ScreenInfo(SavedScreenId("local1"), "Living room", ScreenKind.Telvy)
internal val VideoA = VideoId("aaaaaaaaaaa")
internal val VideoB = VideoId("bbbbbbbbbbb")
internal val VideoC = VideoId("ccccccccccc")
internal val SenderPlaylist = PlaylistId("PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG")

@Suppress("LongParameterList")
internal fun playback(
    videoId: VideoId? = VideoA,
    state: TvPlayState = TvPlayState.Playing,
    position: Duration = 30.seconds,
    at: Instant = Instant.fromEpochMilliseconds(0),
    duration: Duration? = 100.seconds,
    hasPrevious: Boolean = false,
    hasNext: Boolean = false,
    volume: Int? = 40,
    muted: Boolean? = false,
) = TvPlayback(videoId, state, position, at, duration, volume, muted, hasPrevious, hasNext)

internal fun connected(
    approval: ApprovalState = ApprovalState.Active,
    online: Boolean = true,
    playback: TvPlayback? = playback(),
    queue: SenderQueue? = null,
) = SenderState.Connected(SenderTv, approval, online, playback, queue)

internal fun details(id: VideoId, title: String) =
    VideoDetails(Fixtures.video.copy(id = id, title = title), "", null, null, emptyList(), null, emptyList(), false)

/** remote-sender PR-S2 view models: AC-S31/S32/S33 (Connect), AC-S34/S40 (remote), AC-S48/S50/S51 (Watch on phone). */
class SenderViewModelsTest {
    private val dispatcher = StandardTestDispatcher()
    private val sender = FakeRemoteSender()
    private val source = FakeYouTubeSource()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun TestScope.clock() = object : Clock {
        override fun now(): Instant = Instant.fromEpochMilliseconds(testScheduler.currentTime)
    }

    /** AC-S31: digits only (paste with spaces), 12 enable Connect; the code goes to connectWithCode. */
    @Test
    fun senderAcS31CodeFieldKeepsDigitsAndConnects() = runTest(dispatcher) {
        val vm = SenderConnectViewModel(sender, "Telvy (Android)")
        vm.setCode("123 456 789 01")
        advanceUntilIdle()
        assertEquals("12345678901", vm.state.value.code)
        assertFalse(vm.state.value.codeComplete)
        vm.setCode("123 456-789 012 999")
        advanceUntilIdle()
        assertTrue(vm.state.value.codeComplete)
        vm.connectWithCode()
        advanceUntilIdle()
        assertEquals(listOf("code:123456789012:true"), sender.calls)
    }

    /** AC-S31: a failed attempt keeps its error for the screen (not found / network / invalid). */
    @Test
    fun senderAcS31ErrorsAreShown() = runTest(dispatcher) {
        val vm = SenderConnectViewModel(sender, "Telvy (Android)")
        listOf(SenderError.CodeNotFound, SenderError.Network, SenderError.InvalidCode).forEach { error ->
            sender.result = SenderResult.Failed(error)
            vm.setCode("123456789012")
            vm.connectWithCode()
            advanceUntilIdle()
            assertEquals(error, vm.state.value.error)
            assertEquals(ConnectPhase.Browsing, vm.state.value.phase)
        }
    }

    /** AC-S31: discovery runs only while started and lists what the sender finds. */
    @Test
    fun senderAcS31DiscoveryWhileShown() = runTest(dispatcher) {
        val vm = SenderConnectViewModel(sender, "Telvy (Android)")
        assertNull(vm.state.value.discovery)
        val found = DiscoveryState.Found(emptyList(), searching = false)
        sender.discoveryFlow = flowOf(DiscoveryState.Searching, found)
        vm.startDiscovery()
        advanceUntilIdle()
        assertEquals(found, vm.state.value.discovery)
        vm.stopDiscovery()
    }

    /** AC-S32: after pairing the phase is Waiting until Active (Connected), NoResponse with Try again repeating it. */
    @Test
    fun senderAcS32WaitingUntilActive() = runTest(dispatcher) {
        val vm = SenderConnectViewModel(sender, "Telvy (Android)")
        vm.setCode("123456789012")
        sender.state.value = connected(ApprovalState.WaitingForTv)
        vm.connectWithCode()
        advanceUntilIdle()
        assertEquals(ConnectPhase.Waiting("Living room"), vm.state.value.phase)
        sender.state.value = connected(ApprovalState.NoResponse)
        advanceUntilIdle()
        assertEquals(ConnectPhase.NoResponse("Living room"), vm.state.value.phase)
        vm.tryAgain()
        advanceUntilIdle()
        assertEquals(listOf("code:123456789012:true", "disconnect", "code:123456789012:true"), sender.calls)
        sender.state.value = connected(ApprovalState.Active)
        advanceUntilIdle()
        assertEquals(ConnectPhase.Connected, vm.state.value.phase)
        vm.onConnectedHandled()
        advanceUntilIdle()
        assertEquals(ConnectPhase.Browsing, vm.state.value.phase)
    }

    /** AC-S32: an already Active TV does not count as connected before a new attempt bound. */
    @Test
    fun senderAcS32PreviousActiveTvIsNotTheNewConnection() = runTest(dispatcher) {
        sender.state.value = connected()
        val vm = SenderConnectViewModel(sender, "Telvy (Android)")
        advanceUntilIdle()
        assertEquals(ConnectPhase.Browsing, vm.state.value.phase)
    }

    /** AC-S33: Remember on by default; off → session-only; unavailable storage → forced off. */
    @Test
    fun senderAcS33Remember() = runTest(dispatcher) {
        val vm = SenderConnectViewModel(sender, "Telvy (Android)")
        advanceUntilIdle()
        assertTrue(vm.state.value.remember)
        vm.setRemember(false)
        vm.setCode("123456789012")
        vm.connectWithCode()
        advanceUntilIdle()
        assertEquals("code:123456789012:false", sender.calls.last())
        vm.setRemember(true)
        sender.canRemember.value = false
        advanceUntilIdle()
        assertFalse(vm.state.value.remember)
        assertFalse(vm.state.value.canRemember)
    }

    /** AC-S34: commands only while Active and online; each control maps to its command. */
    @Test
    fun senderAcS34ControlsMapToCommandsOnlyWhileActiveAndOnline() = runTest(dispatcher) {
        val vm = SenderControlViewModel(sender, source, clock())
        sender.state.value = connected(ApprovalState.WaitingForTv)
        advanceUntilIdle()
        vm.playPause()
        advanceUntilIdle()
        assertTrue(sender.commands.isEmpty())
        sender.state.value = connected(online = false)
        advanceUntilIdle()
        vm.playPause()
        advanceUntilIdle()
        assertTrue(sender.commands.isEmpty())
        val queue = SenderQueue(listOf(VideoA, VideoB), 0, SenderPlaylist)
        sender.state.value = connected(queue = queue)
        advanceUntilIdle()
        vm.playPause()
        vm.seekBy(-SenderControlViewModel.SeekStep)
        vm.seekBy(SenderControlViewModel.SeekStep)
        vm.seekTo(50.seconds)
        vm.previous()
        vm.next()
        vm.setVolume(70)
        vm.toggleMute()
        vm.stop()
        vm.playQueueItem(1)
        advanceUntilIdle()
        assertEquals(
            listOf(
                SenderCommand.Pause,
                SenderCommand.SeekBy((-10).seconds),
                SenderCommand.SeekBy(10.seconds),
                SenderCommand.SeekTo(50.seconds),
                SenderCommand.Previous,
                SenderCommand.Next,
                SenderCommand.SetVolume(70, null),
                SenderCommand.SetVolume(40, true),
                SenderCommand.Stop,
                SenderCommand.PlayQueue(listOf(VideoA, VideoB), 1, SenderPlaylist, Duration.ZERO),
            ),
            sender.commands,
        )
        vm.disconnect()
        advanceUntilIdle()
        assertEquals("disconnect", sender.calls.last())
    }

    /** AC-S34: the position moves with the clock while Playing only, clamped to the duration. */
    @Test
    fun senderAcS34PositionMovesWhilePlayingOnly() {
        val start = Instant.fromEpochMilliseconds(0)
        assertEquals(40.seconds, playback(position = 30.seconds, at = start).positionAt(start + 10.seconds))
        assertEquals(100.seconds, playback(position = 95.seconds, at = start).positionAt(start + 10.seconds))
        assertEquals(
            30.seconds,
            playback(state = TvPlayState.Paused, position = 30.seconds, at = start).positionAt(start + 10.seconds),
        )
    }

    /** AC-S40: one lookup per new video, at most one per 2 s, cached; a failure shows the fallback (null title). */
    @Test
    fun senderAcS40TitleLookupIsCachedAndRateLimited() = runTest(dispatcher) {
        source.videoDetailsResult = AppResult.Success(details(VideoA, "Title A"))
        val vm = SenderControlViewModel(sender, source, clock())
        sender.state.value = connected(playback = playback(VideoA))
        runCurrent()
        assertEquals("Title A", vm.state.value.nowPlaying?.title)
        source.videoDetailsResult = AppResult.Failure(AppError.Network("offline"))
        sender.state.value = connected(playback = playback(VideoB))
        runCurrent()
        assertEquals(1, source.calls.count { it.startsWith("videoDetails") }, "B waits for the 2 s limit")
        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(2, source.calls.count { it.startsWith("videoDetails") })
        assertNull(vm.state.value.nowPlaying?.title)
        sender.state.value = connected(playback = playback(VideoA))
        advanceUntilIdle()
        assertEquals("Title A", vm.state.value.nowPlaying?.title)
        assertEquals(2, source.calls.count { it.startsWith("videoDetails") }, "A is cached")
    }

    /** Reviewer nit: an account switch on the phone clears the title cache and looks the current video up again. */
    @Test
    fun senderAccountSwitchClearsTheTitleCache() = runTest(dispatcher) {
        val resets = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        source.videoDetailsResult = AppResult.Success(details(VideoA, "Title A"))
        val vm = SenderControlViewModel(sender, source, clock(), resets)
        sender.state.value = connected(playback = playback(VideoA))
        advanceUntilIdle()
        source.videoDetailsResult = AppResult.Success(details(VideoA, "Title A (other account)"))
        resets.tryEmit(Unit)
        advanceUntilIdle()
        assertEquals("Title A (other account)", vm.state.value.nowPlaying?.title)
        assertEquals(2, source.calls.count { it.startsWith("videoDetails") })
    }

    /** AC-S48/AC-S50: Watch on phone only while Active, online and with a video; the result opens with its data. */
    @Test
    fun senderAcS50WatchOnPhoneRules() = runTest(dispatcher) {
        source.videoDetailsResult = AppResult.Success(details(VideoA, "Title A"))
        val vm = SenderControlViewModel(sender, source, clock())
        listOf(
            connected(ApprovalState.WaitingForTv),
            connected(online = false),
            connected(playback = playback(videoId = null)),
        ).forEach {
            sender.state.value = it
            advanceUntilIdle()
            assertFalse(vm.state.value.canWatchOnPhone)
            vm.requestWatchOnPhone()
            assertNull(vm.state.value.takeBackSheet)
        }
        sender.state.value = connected()
        advanceUntilIdle()
        vm.requestWatchOnPhone()
        advanceUntilIdle()
        assertEquals("Title A", vm.state.value.takeBackSheet?.video?.title)
        sender.takeBackResult = TakeBackResult.Open(VideoA, SenderPlaylist, 42.seconds, tvUpdated = false)
        val open = vm.watchOnPhone(TvAfterTakeBack.LeavePaused)
        assertEquals(TakeBackOpen(VideoA, SenderPlaylist, 42.seconds), open)
        assertEquals("takeBack:LeavePaused", sender.calls.last())
        assertEquals(SenderNotice.PauseFailed, vm.notice.value)
        advanceUntilIdle()
        assertNull(vm.state.value.takeBackSheet)
    }

    /**
     * AC-S51: a relayed (forged) state before and after the tap never opens anything by itself; the opened video is
     * the one whose title the sheet showed.
     */
    @Test
    fun senderAcS51ForgedStateNeverOpensAnotherVideo() = runTest(dispatcher) {
        source.videoDetailsResult = AppResult.Success(details(VideoA, "Title A"))
        val vm = SenderControlViewModel(sender, source, clock())
        sender.state.value = connected(playback = playback(VideoC))
        sender.state.value = connected(playback = playback(VideoA))
        advanceUntilIdle()
        assertNull(vm.watchOnPhone(TvAfterTakeBack.Stop), "nothing without the user's tap")
        assertTrue(sender.calls.none { it.startsWith("takeBack") })
        vm.requestWatchOnPhone()
        runCurrent()
        val shown = vm.state.value.takeBackSheet?.video?.videoId
        // A forged nowPlaying arrives after the sheet opened; takeBack reports that video.
        sender.state.value = connected(playback = playback(VideoB))
        sender.takeBackResult = TakeBackResult.Open(VideoB, null, 77.seconds, tvUpdated = true)
        val open = vm.watchOnPhone(TvAfterTakeBack.Stop)
        assertEquals(VideoA, shown)
        assertEquals(TakeBackOpen(VideoA, null, Duration.ZERO), open)
        assertNull(vm.notice.value)
    }

    /** "Play on TV"/"Add to TV queue" from the app: failures show the send notice, Add shows "Added". */
    @Test
    fun senderPlayAndAddReportTheirOutcome() = runTest(dispatcher) {
        val vm = SenderControlViewModel(sender, source, clock())
        assertTrue(vm.playOnTv(SenderCommand.PlayQueue(listOf(VideoA), 0, null, Duration.ZERO)))
        assertTrue(vm.addToQueue(VideoB))
        assertEquals(SenderNotice.AddedToQueue, vm.notice.value)
        sender.result = SenderResult.Failed(SenderError.RateLimited)
        assertFalse(vm.playOnTv(SenderCommand.PlayQueue(listOf(VideoA), 0, null, Duration.ZERO)))
        assertEquals(SenderNotice.SendFailed, vm.notice.value)
    }
}
