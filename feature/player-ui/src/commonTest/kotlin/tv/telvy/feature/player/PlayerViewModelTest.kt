@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.model.Segment
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.model.VideoCodec
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.player.api.AudioPreference
import tv.telvy.player.api.AudioTrackId
import tv.telvy.player.api.AvailableTracks
import tv.telvy.player.api.CodecPreference
import tv.telvy.player.api.CurrentFormat
import tv.telvy.player.api.DecoderKind
import tv.telvy.player.api.DisplayMode
import tv.telvy.player.api.FrameRateController
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerError
import tv.telvy.player.api.PlayerState
import tv.telvy.player.api.SegmentAction
import tv.telvy.player.api.SegmentProvider
import tv.telvy.player.api.SubtitlePreference
import tv.telvy.player.api.VideoQuality
import tv.telvy.player.api.VideoQualityPreference
import tv.telvy.player.testing.FakeFrameRateController
import tv.telvy.player.testing.FakePlayerController
import tv.telvy.player.testing.FakeSegmentProvider
import tv.telvy.player.testing.PlayerFixtures
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class PlayerViewModelTest {
    private val sink = RecordingLogSink()
    private val previousSink = Log.sink
    private val previousLevel = Log.minLevel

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

    /** AC-26: one load with an item from streams + details and the §3.7.3 step 2 preferences from settings. */
    @Test
    fun ac26ResolveLoadsOnceWithSettingsPreferences() = test {
        val settings = MapSettings(
            mapOf(
                AppSettings.PreferredMaxHeight to 720,
                AppSettings.PreferredCodec to "VP9",
                AppSettings.PreferredAudioLanguage to "de",
                AppSettings.SubtitleLanguage to "en",
                AppSettings.PlaybackSpeed to 1.5f,
            ),
        )
        val engine = FakeEngine(defaults = PlaybackDefaults(allowSoftwareDecoding = false, preferHdr = true))
        val h = PlayerHarness(engine = engine, settings = settings, startPosition = 42.seconds)
        assertEquals(listOf("load(${PlayerTestData.videoId})"), h.controller.commands)
        val prefs = h.controller.state.value.preferences!!
        assertEquals(VideoQualityPreference.Auto(720), prefs.quality)
        assertEquals(CodecPreference.Prefer(VideoCodec.VP9), prefs.codec)
        assertFalse(prefs.allowSoftwareDecoding)
        assertTrue(prefs.preferHdr)
        assertEquals(AudioPreference.Language("de"), prefs.audio)
        assertEquals(SubtitlePreference.Language("en"), prefs.subtitles)
        assertEquals(1.5f, prefs.speed)
        assertEquals(42.seconds, h.controller.progress.value.position)
        val state = h.viewModel.state.value
        assertEquals("Fixture video", state.title)
        assertFalse(state.isResolving)
        assertEquals(1, engine.created)
    }

    /** settings-feature §6: SoftwareDecoding "on"/"off" override the engine default; "auto" keeps it. */
    @Test
    fun settingsSoftwareDecodingMapsToPreferences() {
        listOf("on" to true, "off" to false, "auto" to false, "bogus" to false).forEach { (mode, expected) ->
            test {
                val settings = MapSettings(mapOf(AppSettings.SoftwareDecoding to mode))
                val engine = FakeEngine(defaults = PlaybackDefaults(allowSoftwareDecoding = false, preferHdr = false))
                val h = PlayerHarness(engine = engine, settings = settings)
                assertEquals(expected, h.controller.state.value.preferences!!.allowSoftwareDecoding, mode)
            }
        }
        test {
            val engine = FakeEngine(defaults = PlaybackDefaults(allowSoftwareDecoding = true, preferHdr = false))
            val h = PlayerHarness(engine = engine, settings = MapSettings(mapOf(AppSettings.SoftwareDecoding to "off")))
            assertFalse(h.controller.state.value.preferences!!.allowSoftwareDecoding)
        }
    }

    /** AC-26: invalid codec → Auto, PlaybackSpeed 9 → 1.0, blank languages → Default/Off, no height cap. */
    @Test
    fun ac26InvalidAndBlankSettingsFallBack() = test {
        val settings = MapSettings(
            mapOf(
                AppSettings.PreferredCodec to "mpeg2",
                AppSettings.PlaybackSpeed to 9f,
                AppSettings.PreferredAudioLanguage to "  ",
                AppSettings.SubtitleLanguage to "",
            ),
        )
        val h = PlayerHarness(settings = settings)
        val prefs = h.controller.state.value.preferences!!
        assertEquals(VideoQualityPreference.Auto(null), prefs.quality)
        assertEquals(CodecPreference.Auto, prefs.codec)
        assertEquals(1.0f, prefs.speed)
        assertEquals(AudioPreference.Default, prefs.audio)
        assertEquals(SubtitlePreference.Off, prefs.subtitles)
    }

    /** AC-26: the item carries title, channel name and the allow-listed https artwork (bestFor(1280)). */
    @Test
    fun ac26ItemMetadata() = test {
        val recording = RecordingEngine()
        PlayerHarness(engine = recording)
        val item = recording.recorder.items.single()
        assertEquals("Fixture video", item.metadata.title)
        assertEquals(PlayerTestData.video.channel.name, item.metadata.artist)
        assertEquals(PlayerTestData.artwork.url, item.metadata.artworkUrl)
        assertFalse(item.isLive)
    }

    /** AC-27: a details or streams failure gives Resolve(error); Retry re-requests both. */
    @Test
    fun ac27ResolveFailureAndRetry() = test {
        val source = PlayerTestData.source()
        val error = AppError.Network("offline")
        source.streamsResult = AppResult.Failure(error)
        val h = PlayerHarness(source = source)
        assertEquals(PlayerScreenError.Resolve(error), h.viewModel.state.value.error)
        assertTrue(h.controller.commands.isEmpty())

        source.streamsResult = AppResult.Success(PlayerFixtures.streamInfo())
        source.videoDetailsResult = AppResult.Failure(AppError.Http(500, "x"))
        h.viewModel.retry()
        assertEquals(PlayerScreenError.Resolve(AppError.Http(500, "x")), h.viewModel.state.value.error)
        source.videoDetailsResult = AppResult.Success(PlayerTestData.details)
        h.viewModel.retry()
        assertNull(h.viewModel.state.value.error)
        assertEquals(3, source.count("videoDetails"))
        assertEquals(3, source.calls.count { it.startsWith("streams(") && it.endsWith("false)") })
        assertEquals(1, h.controller.commands.count { it.startsWith("load") })
    }

    /** AC-28: SourceExpired at 42 s → one refresh and a reload at 42 s keeping playWhenReady; loop protection. */
    @Test
    fun ac28SourceExpiredRefreshesOnceThenShowsError() = test {
        val h = PlayerHarness()
        h.controller.becomeReady()
        h.controller.advanceTo(42.seconds)
        h.controller.fail(PlayerError.SourceExpired("403"))
        assertEquals(1, h.source.refreshCount())
        assertEquals(2, h.controller.commands.count { it.startsWith("load") })
        assertEquals(42.seconds, h.controller.progress.value.position)
        assertTrue(h.controller.state.value.playWhenReady)
        assertNull(h.viewModel.state.value.error)

        h.clock.now += 10.seconds
        h.controller.becomeReady()
        h.controller.fail(PlayerError.SourceExpired("403"))
        assertEquals(1, h.source.refreshCount())
        assertIs<PlayerError.SourceExpired>((h.viewModel.state.value.error as PlayerScreenError.Playback).error)

        h.viewModel.retry()
        assertEquals(2, h.source.refreshCount())
        assertEquals(3, h.controller.commands.count { it.startsWith("load") })
        assertNull(h.viewModel.state.value.error)
    }

    /** AC-28: a refresh failure shows Playback(SourceExpired). */
    @Test
    fun ac28RefreshFailureShowsError() = test {
        val h = PlayerHarness()
        h.controller.becomeReady()
        h.source.streamsResult = AppResult.Failure(AppError.Network("offline"))
        h.controller.fail(PlayerError.SourceExpired("403"))
        val error = assertIs<PlayerScreenError.Playback>(h.viewModel.state.value.error)
        assertIs<PlayerError.SourceExpired>(error.error)
        assertEquals(1, h.controller.commands.count { it.startsWith("load") })
    }

    /** AC-28: a SourceExpired more than 30 s after the reload refreshes automatically again. */
    @Test
    fun ac28SourceExpiredAfterWindowRefreshesAgain() = test {
        val h = PlayerHarness()
        h.controller.becomeReady()
        h.controller.fail(PlayerError.SourceExpired("403"))
        h.clock.now += 31.seconds
        h.controller.becomeReady()
        h.controller.fail(PlayerError.SourceExpired("403"))
        assertEquals(2, h.source.refreshCount())
        assertNull(h.viewModel.state.value.error)
    }

    /** AC-29: resuming near expiresAt refreshes and reloads at the position before any play command. */
    @Test
    fun ac29ProactiveRefreshOnResume() = test {
        val clock = tv.telvy.core.testing.FakeClock(kotlin.time.Instant.fromEpochSeconds(1_800_000_000))
        val source = PlayerTestData.source()
        source.streamsResult = AppResult.Success(PlayerFixtures.streamInfo().copy(expiresAt = clock.now + 30.seconds))
        val h = PlayerHarness(source = source, clock = clock)
        h.controller.becomeReady()
        h.controller.advanceTo(15.seconds)
        h.viewModel.togglePlayPause()
        assertEquals("pause", h.controller.commands.last())
        val before = h.controller.commands.size
        h.viewModel.togglePlayPause()
        val after = h.controller.commands.drop(before)
        assertEquals(listOf("load(${PlayerTestData.videoId})"), after)
        assertEquals(1, source.refreshCount())
        assertEquals(15.seconds, h.controller.progress.value.position)
        assertTrue(h.controller.state.value.playWhenReady)
    }

    /** AC-29: with expiresAt far ahead, resume just plays. */
    @Test
    fun ac29NoRefreshWhenFarFromExpiry() = test {
        val clock = tv.telvy.core.testing.FakeClock(kotlin.time.Instant.fromEpochSeconds(1_800_000_000))
        val source = PlayerTestData.source()
        val streams = PlayerFixtures.streamInfo().copy(expiresAt = clock.now + 6_000.seconds)
        source.streamsResult = AppResult.Success(streams)
        val h = PlayerHarness(source = source, clock = clock)
        h.controller.becomeReady()
        h.viewModel.togglePlayPause()
        h.viewModel.togglePlayPause()
        assertEquals("play", h.controller.commands.last())
        assertEquals(0, source.refreshCount())
    }

    /** AC-30: each select* calls the controller once, preferences reflect it, settings are never written. */
    @Test
    fun ac30MenusCallControllerWithoutPersisting() = test {
        val h = PlayerHarness()
        h.controller.becomeReady()
        val vm = h.viewModel
        val quality = VideoQuality(720, 30, false)
        vm.openMenu(PlayerMenu.Quality)
        vm.selectQuality(VideoQualityPreference.Fixed(quality))
        assertNull(vm.state.value.menu)
        vm.selectCodec(CodecPreference.Prefer(VideoCodec.H264))
        vm.selectAudio(AudioPreference.Language("de"))
        vm.selectSpeed(1.25f)
        vm.selectSubtitles(SubtitlePreference.Off)
        val commands = h.controller.commands.drop(1)
        assertEquals(
            listOf(
                "setVideoQuality(Fixed(quality=$quality))",
                "setCodecPreference(Prefer(codec=H264))",
                "setAudio(Language(tag=de))",
                "setSpeed(1.25)",
                "setSubtitles(Off)",
            ),
            commands,
        )
        val prefs = vm.state.value.player.preferences!!
        assertEquals(VideoQualityPreference.Fixed(quality), prefs.quality)
        assertEquals(CodecPreference.Prefer(VideoCodec.H264), prefs.codec)
        assertEquals(1.25f, prefs.speed)
        assertEquals(0, h.settings.writes)
        assertEquals(listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f, 4f), PlayerViewModel.Speeds)
    }

    /** AC-30: Quality and Codec are hidden for live items and when only one choice exists. */
    @Test
    fun ac30QualityAndCodecVisibility() {
        val tracks = AvailableTracks(
            codecs = listOf(VideoCodec.VP9, VideoCodec.H264),
            qualities = listOf(VideoQuality(1080, 30, false), VideoQuality(720, 30, false)),
            audioTracks = emptyList(),
            subtitles = emptyList(),
        )
        val vod = PlayerState.Initial.copy(tracks = tracks)
        assertEquals(
            listOf(PlayerMenu.Quality, PlayerMenu.Codec, PlayerMenu.Speed, PlayerMenu.Subtitles),
            mainMenuItems(vod),
        )
        assertEquals(listOf(PlayerMenu.Speed, PlayerMenu.Subtitles), mainMenuItems(vod.copy(isLive = true)))
        val singleTracks = tracks.copy(codecs = listOf(VideoCodec.H264), qualities = tracks.qualities.take(1))
        val single = vod.copy(tracks = singleTracks)
        assertEquals(listOf(PlayerMenu.Speed, PlayerMenu.Subtitles), mainMenuItems(single))
    }

    /** AC-32: the overlay hides after 5 s of virtual time while playing, not while paused or with a menu open. */
    @Test
    fun ac32OverlayAutoHide() = test {
        val h = PlayerHarness()
        advanceTimeBy(6.seconds)
        assertTrue(h.viewModel.state.value.overlayVisible, "not playing yet")
        h.controller.becomeReady()
        advanceTimeBy(4.seconds)
        assertTrue(h.viewModel.state.value.overlayVisible)
        advanceTimeBy(1.seconds + 1.milliseconds)
        assertFalse(h.viewModel.state.value.overlayVisible)

        h.viewModel.onUserActivity()
        h.viewModel.openMenu(PlayerMenu.Main)
        advanceTimeBy(10.seconds)
        assertTrue(h.viewModel.state.value.overlayVisible, "menu open")
        h.viewModel.closeMenu()
        h.viewModel.togglePlayPause()
        h.viewModel.onUserActivity()
        advanceTimeBy(10.seconds)
        assertTrue(h.viewModel.state.value.overlayVisible, "paused")
        h.viewModel.togglePlayPause()
        advanceTimeBy(5.seconds + 1.milliseconds)
        assertFalse(h.viewModel.state.value.overlayVisible)
    }

    /** AC-35: AFR enabled → one switch to the 50 Hz mode for 25 fps; clearing restores, then releases. */
    @Test
    fun ac35AfrSwitchesAndRestoresBeforeRelease() = test {
        val log = mutableListOf<String>()
        val mode60 = DisplayMode(1, 1920, 1080, 60f)
        val mode50 = DisplayMode(2, 1920, 1080, 50f)
        val display = LoggingFrameRate(FakeFrameRateController(listOf(mode60, mode50), mode60), log)
        val controller = LoggingController(log)
        val engine = FakeEngine(controller = controller, frameRateController = display)
        val h = PlayerHarness(engine = engine, settings = MapSettings(mapOf(AppSettings.AfrEnabled to true)))
        controller.becomeReady(format(25f))
        assertEquals(listOf(mode50), display.fake.switches)
        h.clear()
        assertEquals(1, display.fake.restoreCount)
        assertEquals(listOf("switch", "restore", "release"), log)
    }

    /** AC-35: AFR disabled → no switch. */
    @Test
    fun ac35AfrDisabledNoSwitch() = test {
        val mode60 = DisplayMode(1, 1920, 1080, 60f)
        val display = FakeFrameRateController(listOf(mode60, DisplayMode(2, 1920, 1080, 50f)), mode60)
        val h = PlayerHarness(engine = FakeEngine(frameRateController = display))
        h.controller.becomeReady(format(25f))
        assertTrue(display.switches.isEmpty())
    }

    /** AC-36: on finish a 5 s countdown navigates to the first related video; user activity cancels it. */
    @Test
    fun ac36UpNextCountdownNavigates() = test {
        val h = PlayerHarness()
        val routes = mutableListOf<PlayerRoute>()
        backgroundScope.launch { h.viewModel.navigateTo.collect { routes += it } }
        assertTrue(h.viewModel.state.value.hasNext)
        h.controller.becomeReady()
        h.controller.finish()
        assertEquals(UpNext(PlayerTestData.next, 5.seconds), h.viewModel.state.value.upNext)
        advanceTimeBy(2.seconds + 1.milliseconds)
        assertEquals(3.seconds, h.viewModel.state.value.upNext?.countdown)
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(listOf(PlayerRoute(PlayerTestData.next.id.value)), routes)
    }

    /** AC-36: user activity stops the countdown (card stays); Media Next / playUpNext plays it now. */
    @Test
    fun ac36UserActivityCancelsAndPlayUpNextNavigates() = test {
        val h = PlayerHarness()
        val routes = mutableListOf<PlayerRoute>()
        backgroundScope.launch { h.viewModel.navigateTo.collect { routes += it } }
        h.controller.becomeReady()
        h.controller.finish()
        h.viewModel.onUserActivity()
        advanceTimeBy(10.seconds)
        assertEquals(UpNext(PlayerTestData.next, null), h.viewModel.state.value.upNext)
        assertTrue(routes.isEmpty())
        h.viewModel.playUpNext()
        runCurrent()
        assertEquals(listOf(PlayerRoute(PlayerTestData.next.id.value)), routes)
    }

    /** AC-36: AutoplayNext = false shows nothing at the end. */
    @Test
    fun ac36AutoplayOffShowsNothing() = test {
        val h = PlayerHarness(settings = MapSettings(mapOf(AppSettings.AutoplayNext to false)))
        h.controller.becomeReady()
        h.controller.finish()
        assertNull(h.viewModel.state.value.upNext)
    }

    /** AC-32/AC-36 (Media Pause): pause() pauses while playing, never replays an ended item, stops the countdown. */
    @Test
    fun ac32PauseNeverReplaysAnEndedItem() = test {
        val h = PlayerHarness()
        val routes = mutableListOf<PlayerRoute>()
        backgroundScope.launch { h.viewModel.navigateTo.collect { routes += it } }
        h.controller.becomeReady()
        h.viewModel.pause()
        assertEquals("pause", h.controller.commands.last())
        h.viewModel.togglePlayPause()
        h.controller.finish()
        val before = h.controller.commands.size
        h.viewModel.pause()
        assertEquals(before, h.controller.commands.size, "no seek/play after the end")
        assertEquals(UpNext(PlayerTestData.next, null), h.viewModel.state.value.upNext)
        advanceTimeBy(10.seconds)
        assertTrue(routes.isEmpty())
    }

    /** AC-32 (Details, §3.1): pauseForDetails after the end sends no command and drops "Up next". */
    @Test
    fun ac32PauseForDetailsAfterEndDropsUpNext() = test {
        val h = PlayerHarness()
        val routes = mutableListOf<PlayerRoute>()
        backgroundScope.launch { h.viewModel.navigateTo.collect { routes += it } }
        h.controller.becomeReady()
        h.controller.finish()
        val before = h.controller.commands.size
        h.viewModel.pauseForDetails()
        assertEquals(before, h.controller.commands.size)
        assertNull(h.viewModel.state.value.upNext)
        advanceTimeBy(10.seconds)
        assertTrue(routes.isEmpty())
    }

    /** AC-37: Ask → Prompt; skipSegment seeks to the end. Skip → transient "Skipped". Default binding is None. */
    @Test
    fun ac37SegmentsPromptAndSkip() = test {
        val ask = Segment(10.seconds, 20.seconds, SegmentCategory.Sponsor)
        val skip = Segment(60.seconds, 70.seconds, SegmentCategory.Intro)
        val provider = FakeSegmentProvider(mapOf(PlayerTestData.videoId to listOf(ask, skip)))
        val segments = FakeSegmentSource(
            provider,
            mapOf(SegmentCategory.Sponsor to SegmentAction.Ask, SegmentCategory.Intro to SegmentAction.Skip),
        )
        val h = PlayerHarness(segments = segments)
        h.controller.becomeReady()
        assertEquals(listOf(ask, skip), h.viewModel.state.value.segments)
        h.controller.advanceTo(12.seconds)
        assertEquals(ask, h.viewModel.state.value.segmentPrompt)
        h.viewModel.skipSegment()
        assertTrue(h.controller.commands.contains("seekTo(20s, SegmentSkip)"))
        assertNull(h.viewModel.state.value.segmentPrompt)

        h.controller.advanceTo(61.seconds)
        assertEquals(skip, h.viewModel.state.value.skipped)
        assertTrue(h.controller.commands.contains("seekTo(1m 10s, SegmentSkip)"))
        advanceTimeBy(4.seconds)
        assertNull(h.viewModel.state.value.skipped)
        assertSame(SegmentProvider.None, SegmentSkipSource.None.provider)
        assertTrue(SegmentSkipSource.None.actions.value.isEmpty())
    }

    /** third-party AC-24: an automatic Skip and skipSegment() after a Prompt each reach onSkipped exactly once. */
    @Test
    fun thirdPartyAc24SkipsAreReportedToTheSegmentSource() = test {
        val ask = Segment(10.seconds, 20.seconds, SegmentCategory.Sponsor)
        val skip = Segment(60.seconds, 70.seconds, SegmentCategory.Intro)
        val provider = FakeSegmentProvider(mapOf(PlayerTestData.videoId to listOf(ask, skip)))
        val segments = FakeSegmentSource(
            provider,
            mapOf(SegmentCategory.Sponsor to SegmentAction.Ask, SegmentCategory.Intro to SegmentAction.Skip),
        )
        val h = PlayerHarness(segments = segments)
        h.controller.becomeReady()
        h.controller.advanceTo(12.seconds)
        assertTrue(segments.skipped.isEmpty(), "a Prompt alone is not a skip")
        h.viewModel.skipSegment()
        assertEquals(listOf(PlayerTestData.videoId to ask), segments.skipped)
        h.controller.advanceTo(61.seconds)
        assertEquals(listOf(PlayerTestData.videoId to ask, PlayerTestData.videoId to skip), segments.skipped)
        h.clear()
    }

    /** AC-38: UnavailablePlayerEngine → EngineUnavailable without any data request; its controller fails loads. */
    @Test
    fun ac38UnavailableEngine() = test {
        val source = PlayerTestData.source()
        val h = PlayerHarness(source = source, engine = UnavailablePlayerEngine)
        assertEquals(PlayerScreenError.EngineUnavailable, h.viewModel.state.value.error)
        assertTrue(source.calls.isEmpty())
        val controller = UnavailablePlayerEngine.createController()
        controller.load(PlayerFixtures.vodItem(), PlayerFixtures.preferences)
        assertEquals(PlaybackStatus.Error, controller.state.value.status)
        assertIs<PlayerError.UnsupportedFormat>(controller.state.value.error)
        h.clear()
    }

    /** AC-39: clearing releases exactly once (on Main); no command reaches the controller afterwards. */
    @Test
    fun ac39ClearReleasesOnceAndBlocksCommands() = test {
        val h = PlayerHarness()
        h.controller.becomeReady()
        h.clear()
        assertEquals("release", h.controller.commands.last())
        assertEquals(1, h.controller.commands.count { it == "release" })
        val size = h.controller.commands.size
        h.viewModel.togglePlayPause()
        h.viewModel.seekBy(10.seconds)
        h.viewModel.selectSpeed(2f)
        h.viewModel.retry()
        assertEquals(size, h.controller.commands.size)
    }

    /** AC-40: state/args toString and all log entries contain no stream URL, sig/pot value or header value. */
    @Test
    fun ac40NoSecretsInStateOrLogs() = test {
        val source = PlayerTestData.source()
        source.streamsResult = AppResult.Success(
            PlayerFixtures.streamInfo(requestHeaders = mapOf("User-Agent" to "FixtureUserAgent/1.0")),
        )
        val h = PlayerHarness(source = source)
        h.controller.becomeReady()
        val url = "https://${PlayerFixtures.STREAM_HOST}/x?sig=${PlayerFixtures.SIG_VALUE}"
        h.controller.fail(PlayerError.Network("GET $url"))
        h.controller.fail(PlayerError.SourceExpired("403 ${PlayerFixtures.POT_VALUE}"))
        h.controller.finish()
        val texts = listOf(h.viewModel.state.value.toString(), h.args.toString()) + sink.entries.map { it.message }
        assertTrue(sink.entries.isNotEmpty())
        val forbidden = listOf(
            PlayerFixtures.STREAM_HOST,
            PlayerFixtures.SIG_VALUE,
            PlayerFixtures.POT_VALUE,
            "FixtureUserAgent",
            "https://",
            "sig=",
            "pot=",
        )
        texts.forEach { text -> forbidden.forEach { assertFalse(it in text, "'$it' leaked in: $text") } }
    }

    private fun format(fps: Float) =
        CurrentFormat(VideoCodec.VP9, 1920, 1080, fps, false, DecoderKind.Hardware, AudioTrackId("a"), null)

    private class LoggingFrameRate(val fake: FakeFrameRateController, private val log: MutableList<String>) :
        FrameRateController by fake {
        override suspend fun switchTo(mode: DisplayMode): Boolean = fake.switchTo(mode).also { log += "switch" }

        override suspend fun restore() {
            log += "restore"
            fake.restore()
        }
    }

    private class LoggingController(private val log: MutableList<String>) : FakePlayerControllerDelegate() {
        override fun release() {
            log += "release"
            super.release()
        }
    }
}

/** Open subclassing point over the final FakePlayerController (delegation). */
open class FakePlayerControllerDelegate(private val fake: FakePlayerController = FakePlayerController()) :
    tv.telvy.player.api.PlayerController by fake {
    fun becomeReady(format: CurrentFormat? = null) = fake.becomeReady(format)
}

/** Records the items passed to load. */
class RecordingEngine : PlayerEngine by FakeEngine() {
    val recorder = ItemRecorder()

    override fun createController(): tv.telvy.player.api.PlayerController = recorder
}

class ItemRecorder(private val fake: FakePlayerController = FakePlayerController()) :
    tv.telvy.player.api.PlayerController by fake {
    val items = mutableListOf<tv.telvy.player.api.PlaybackItem>()

    override fun load(
        item: tv.telvy.player.api.PlaybackItem,
        preferences: tv.telvy.player.api.PlaybackPreferences,
        startPosition: Duration,
        playWhenReady: Boolean,
    ) {
        items += item
        fake.load(item, preferences, startPosition, playWhenReady)
    }
}
