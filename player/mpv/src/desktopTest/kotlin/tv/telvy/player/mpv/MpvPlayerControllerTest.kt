@file:Suppress("InjectDispatcher", "RedundantSuspendModifier", "UnreachableCode", "MagicNumber")

package tv.telvy.player.mpv

import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import tv.telvy.core.model.StreamInfo
import tv.telvy.core.model.VideoCodec
import tv.telvy.core.model.VideoStream
import tv.telvy.player.api.AudioPreference
import tv.telvy.player.api.AudioTrackId
import tv.telvy.player.api.DecoderKind
import tv.telvy.player.api.MediaMetadata
import tv.telvy.player.api.PlaybackItem
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerError
import tv.telvy.player.api.PlayerEvent
import tv.telvy.player.api.SubtitleCue
import tv.telvy.player.api.SubtitleId
import tv.telvy.player.api.SubtitlePreference
import tv.telvy.player.api.VideoQuality
import tv.telvy.player.api.VideoQualityPreference
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Controller behaviour beyond the shared contract: AC-14…AC-21 and AC-23, on the real libmpv. */
@Suppress("TooManyFunctions") // one function per AC case
class MpvPlayerControllerTest {
    private val server = FixtureServer()
    private val prefs = PlaybackPreferences(allowSoftwareDecoding = true)
    private val controllers = mutableListOf<MpvPlayerController>()
    private val scope = CoroutineScope(Dispatchers.Default)

    @AfterTest
    fun tearDown() {
        scope.cancel()
        controllers.forEach { it.release() }
        controllers.forEach { it.awaitReleased() }
    }

    private fun controller(chunk: Long = 16 * 1024, logLevel: String? = null): MpvPlayerController =
        requireRuntime().createController(
            httpClient = server.client(),
            dispatchers = TestDispatchers,
            renderMode = RenderMode.Software,
            userAgent = "Telvy/Test",
            profile = MpvOptions.Profile.Test,
            chunkSize = chunk,
            mpvLogLevel = logLevel,
        ).also { controllers += it }

    private fun MpvPlayerController.withRenderer(): MpvPlayerController = apply {
        attachRenderer().setViewport(320, 180, fit = true)
    }

    private fun test(body: suspend CoroutineScope.() -> Unit) = runBlocking {
        requireRuntime()
        withTimeout(30.seconds) { body() }
    }

    private suspend fun MpvPlayerController.awaitStatus(vararg status: PlaybackStatus) =
        withTimeout(15.seconds) { state.first { it.status in status } }

    private fun loadedPath(controller: MpvPlayerController): String? = controller.handle.getString("path")

    @Test
    fun ac14SeparateStreamsAndInPlaceAudioSwitch() = test {
        val c = controller().withRenderer()
        val events = mutableListOf<PlayerEvent>()
        scope.launch { c.events.collect { events += it } }
        c.load(FixtureServer.item(), prefs, playWhenReady = true)
        c.awaitStatus(PlaybackStatus.Ready)
        val ready = c.state.first { it.current?.decoder == DecoderKind.Software }
        // Video and audio come from two different telvy:// streams.
        assertTrue(loadedPath(c)!!.startsWith("telvy://v/"))
        val tracks = c.handle.getString("track-list").orEmpty()
        assertTrue(Regex("telvy://a/\\d+").containsMatchIn(tracks), tracks)
        val files = server.requests.mapNotNull { it.url.parameters["f"] }.toSet()
        assertTrue("av1-180p.webm" in files && "audio-en.webm" in files, files.toString())
        assertEquals(VideoCodec.AV1, ready.current?.codec)
        assertEquals(180, ready.current?.height)
        assertEquals(AudioTrackId("en.4"), ready.current?.audioTrack)
        // AC-23: hwdec=no → software decoding reported.
        assertEquals(DecoderKind.Software, ready.current?.decoder)

        delay(1.5.seconds)
        val statuses = mutableListOf<PlaybackStatus>()
        val watcher = scope.launch { c.state.collect { statuses += it.status } }
        val before = c.progress.value.position
        val videoPath = loadedPath(c)
        c.setAudio(AudioPreference.Track(AudioTrackId("de.3")))
        c.state.first { it.current?.audioTrack == AudioTrackId("de.3") }
        delay(500.milliseconds)
        watcher.cancel()
        assertEquals(videoPath, loadedPath(c), "video must not be reloaded")
        assertFalse(PlaybackStatus.Loading in statuses, statuses.toString())
        assertTrue(events.none { it is PlayerEvent.ItemEnded })
        assertTrue("audio-de.webm" in server.requests.mapNotNull { it.url.parameters["f"] })
        assertTrue((c.progress.value.position - before).inWholeMilliseconds in 0..1_500)

        // Quality and codec switches keep the position within 1 s.
        for (change in listOf<() -> Unit>(
            { c.setCodecPreference(tv.telvy.player.api.CodecPreference.Prefer(VideoCodec.H264)) },
            { c.setVideoQuality(VideoQualityPreference.Fixed(VideoQuality(90, 30, false))) },
        )) {
            val position = c.progress.value.position
            change()
            c.state.first { it.status == PlaybackStatus.Ready && it.current?.codec == VideoCodec.H264 }
            delay(300.milliseconds)
            val drift = c.progress.value.position - position
            assertTrue(drift.absoluteValue <= 1.3.seconds, "drift $drift")
        }
        assertEquals(90, c.state.value.current?.height)
        assertTrue("h264-90p.mp4" in server.requests.mapNotNull { it.url.parameters["f"] })
    }

    @Test
    fun ac15CuesFollowTheFixtureTimesAndOffClearsThem() = test {
        val c = controller().withRenderer()
        val changes = mutableListOf<Pair<Double, List<SubtitleCue>>>()
        scope.launch {
            c.cues.collect { cues -> changes += (c.handle.getDouble("time-pos") ?: -1.0) to cues }
        }
        c.load(FixtureServer.item(), prefs.copy(subtitles = SubtitlePreference.Language("en")), playWhenReady = true)
        c.awaitStatus(PlaybackStatus.Ready)
        withTimeout(15.seconds) { c.progress.first { it.position >= 7.5.seconds } }
        val shown = changes.filter { it.second.isNotEmpty() }
        val first = shown.first { it.second.single().text == "Hello from Telvy" }
        val second = shown.first { it.second.single().text == "Second cue" }
        assertTrue(abs(first.first - 1.0) <= 0.25, "first cue at ${first.first}")
        assertTrue(abs(second.first - 5.0) <= 0.25, "second cue at ${second.first}")
        val cleared = changes.filter { it.second.isEmpty() && it.first > 1.0 }.map { it.first }
        assertTrue(cleared.any { abs(it - 3.0) <= 0.25 }, "cleared at $cleared")
        assertTrue(cleared.any { abs(it - 7.0) <= 0.25 }, "cleared at $cleared")
        c.seekTo(1.5.seconds)
        c.cues.first { it.isNotEmpty() }
        c.setSubtitles(SubtitlePreference.Off)
        assertEquals(emptyList(), c.cues.first { it.isEmpty() })
    }

    @Test
    fun ac15NativeSubtitleAndOsdDrawingStayDisabled() = test {
        val c = controller()
        val renderer = c.attachRenderer().apply { setViewport(320, 180, fit = true) }
        c.load(
            FixtureServer.item(),
            prefs.copy(subtitles = SubtitlePreference.Track(SubtitleId("en:manual"))),
            startPosition = 2.seconds,
            playWhenReady = false,
        )
        c.awaitStatus(PlaybackStatus.Ready)
        withTimeout(10.seconds) { c.cues.first { it.isNotEmpty() } }
        val withCue = grabAt(c, renderer)
        // Control: with mpv's own subtitle drawing switched on, the same frame does differ.
        c.handle.setProperty("sub-visibility", "yes")
        val drawn = grabAt(c, renderer)
        assertFalse(withCue.contentEquals(drawn), "control: mpv-drawn subtitles must change the frame")
        c.handle.setProperty("sub-visibility", "no")
        c.setSubtitles(SubtitlePreference.Off)
        c.cues.first { it.isEmpty() }
        val withoutCue = grabAt(c, renderer)
        assertTrue(withCue.contentEquals(withoutCue), "subtitles were drawn into the video frame")
        assertEquals("0", c.handle.getString("options/osd-level"))
    }

    /** Re-renders the paused frame at exactly 2.0 s and returns its RGB bytes. */
    private suspend fun grabAt(c: MpvPlayerController, renderer: MpvRenderer): ByteArray {
        val before = renderer.frames.acquireFront()?.sequence ?: 0
        c.handle.command("seek", "2.0", "absolute+exact")
        withTimeout(5.seconds) {
            while ((renderer.frames.acquireFront()?.sequence ?: 0) <= before) delay(20.milliseconds)
        }
        return grab(renderer)
    }

    private suspend fun grab(renderer: MpvRenderer): ByteArray {
        delay(300.milliseconds)
        val frame = requireNotNull(renderer.frames.acquireFront()) { "no frame rendered" }
        return ByteArray(frame.bytes.toInt()).also { frame.pixels.read(0, it, 0, it.size) }
            .filterIndexed { i, _ -> i % 4 != 3 }.toByteArray() // ignore the undefined X byte of bgr0
    }

    @Test
    fun ac16SpeedIsPitchCorrectedAndVolumeIsScaled() = test {
        val c = controller().withRenderer()
        c.load(FixtureServer.item(), prefs, playWhenReady = true)
        c.awaitStatus(PlaybackStatus.Ready)
        c.setSpeed(2.0f)
        delay(500.milliseconds)
        val start = c.handle.getDouble("time-pos")!!
        val t0 = System.nanoTime()
        delay(2.seconds)
        val advanced = c.handle.getDouble("time-pos")!! - start
        val real = (System.nanoTime() - t0) / 1e9
        assertTrue(abs(advanced / real - 2.0) <= 0.3, "advanced $advanced s in $real s")
        assertEquals(2.0, c.handle.getDouble("speed"))
        assertEquals("yes", c.handle.getString("audio-pitch-correction"))
        c.setVolume(0.5f)
        delay(200.milliseconds)
        assertEquals(50.0, c.handle.getDouble("volume"))
        c.setVolume(0f)
        delay(200.milliseconds)
        assertEquals(0.0, c.handle.getDouble("volume"))
    }

    private suspend fun errorAfterAudioSwitch(mode: FixtureServer.Mode): Pair<PlayerError, Duration> {
        val c = controller().withRenderer()
        c.load(FixtureServer.item(), prefs, playWhenReady = true)
        c.awaitStatus(PlaybackStatus.Ready)
        c.progress.first { it.position >= 1.seconds }
        server.mode = mode
        val position = c.progress.value.position
        c.setAudio(AudioPreference.Track(AudioTrackId("de.3")))
        val state = c.awaitStatus(PlaybackStatus.Error)
        val kept = c.progress.value.position
        assertTrue((kept - position).absoluteValue <= 1.seconds, "position $position → $kept")
        server.mode = FixtureServer.Mode.Ok
        return state.error!! to kept
    }

    private fun assertSanitized(error: PlayerError) {
        listOf("://", FixtureServer.SIG, FixtureServer.POT, "sig=", "pot=").forEach {
            assertFalse(error.detail.contains(it), "'${error.detail}' contains $it")
        }
    }

    @Test
    fun ac17Http403And410AreSourceExpiredWithPositionKept() = test {
        for (mode in listOf(FixtureServer.Mode.Forbidden, FixtureServer.Mode.Gone)) {
            val (error, _) = errorAfterAudioSwitch(mode)
            assertIs<PlayerError.SourceExpired>(error, mode.name)
            assertSanitized(error)
            // Detected inside mpv's stream callback, handled on the engine thread (libmpv is not reentrant there).
            assertEquals("mpv-engine", controllers.last().errorThread)
        }
    }

    @Test
    fun ac17ConnectionResetIsNetwork() = test {
        val (error, _) = errorAfterAudioSwitch(FixtureServer.Mode.Reset)
        assertIs<PlayerError.Network>(error)
        assertSanitized(error)
    }

    @Test
    fun ac17CorruptedMediaIsUnsupportedFormatOrDecoder() = test {
        val garbage = ByteArray(64 * 1024) { (it * 31 + 7).toByte() }
        server.routes["/corrupt"] = {
            respond(garbage, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "${garbage.size}"))
        }
        val c = controller().withRenderer()
        val item =
            itemWithVideoUrl(
                "https://${FixtureServer.STREAM_HOST}/corrupt?sig=${FixtureServer.SIG}&pot=${FixtureServer.POT}"
            )
        c.load(item, prefs, playWhenReady = true)
        val error = c.awaitStatus(PlaybackStatus.Error).error!!
        assertTrue(error is PlayerError.UnsupportedFormat || error is PlayerError.Decoder, error.toString())
        assertSanitized(error)
    }

    private fun itemWithVideoUrl(url: String, headers: Map<String, String> = emptyMap()): PlaybackItem {
        val base = FixtureServer.streams(headers = headers)
        val video = VideoStream(url, VideoCodec.VP9, 320, 180, 30, 1000, false, "video/webm")
        val streams =
            StreamInfo(base.videoId, listOf(video), base.audio, base.subtitles, null, null, requestHeaders = headers)
        return PlaybackItem(base.videoId, streams, isLive = false, metadata = MediaMetadata("Fixture", null, null))
    }

    private fun io.ktor.client.engine.mock.MockRequestHandleScope.redirect(location: String) =
        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, location))

    @Test
    fun ac18RedirectToAnotherHostGetsNoItemHeaders() = test {
        server.routes["/redirect-other"] = {
            redirect(FixtureServer.streamUrl("vp9-180p.webm", FixtureServer.OTHER_STREAM_HOST))
        }
        val c = controller().withRenderer()
        val url = "https://${FixtureServer.STREAM_HOST}/redirect-other?sig=${FixtureServer.SIG}"
        c.load(itemWithVideoUrl(url, FixtureServer.ITEM_HEADERS), prefs, playWhenReady = true)
        c.awaitStatus(PlaybackStatus.Ready)
        val first = server.requests.filter { it.url.encodedPath == "/redirect-other" }
        val second = server.requests.filter { it.url.host == FixtureServer.OTHER_STREAM_HOST }
        assertTrue(first.isNotEmpty() && second.isNotEmpty())
        first.forEach { assertEquals("https://www.youtube.com/", it.headers["Referer"]) }
        first.forEach { assertEquals("FixtureUserAgent/1.0", it.headers[HttpHeaders.UserAgent]) }
        second.forEach { request ->
            assertEquals(null, request.headers["Referer"])
            assertFalse(request.headers.getAll(HttpHeaders.UserAgent).orEmpty().contains("FixtureUserAgent/1.0"))
        }
        // Every request carries a bounded Range of at most 10 MiB.
        server.requests.filter { it.url.parameters["f"]?.endsWith(".vtt") != true }.forEach { request ->
            val range = assertNotNull(request.headers[HttpHeaders.Range], request.url.encodedPath)
            val (from, to) = range.removePrefix("bytes=").split('-').map { it.toLong() }
            assertTrue(to - from + 1 in 1..StreamBridge.MAX_CHUNK, range)
        }
    }

    @Test
    fun ac18CleartextRedirectFailsWithoutRequest() = test {
        server.routes["/redirect-http"] = {
            redirect("http://plain.example.com/v.webm?f=vp9-180p.webm")
        }
        val c = controller().withRenderer()
        c.load(itemWithVideoUrl("https://${FixtureServer.STREAM_HOST}/redirect-http?sig=x"), prefs)
        val error = c.awaitStatus(PlaybackStatus.Error).error
        assertIs<PlayerError.Network>(error)
        assertTrue(server.requests.none { it.url.host == "plain.example.com" })
    }

    @Test
    fun ac18MoreThanFiveRedirectsFail() = test {
        server.routes["/loop"] = { request ->
            val n = (request.url.parameters["n"]?.toInt() ?: 0) + 1
            redirect("https://${FixtureServer.STREAM_HOST}/loop?n=$n")
        }
        val c = controller().withRenderer()
        c.load(itemWithVideoUrl("https://${FixtureServer.STREAM_HOST}/loop?n=0"), prefs)
        val error = c.awaitStatus(PlaybackStatus.Error).error
        assertIs<PlayerError.Network>(error, error.toString())
        // Hops 0…5 are requested (the original + 5 redirects); the 6th redirect target never is.
        val hops = server.requests.filter { it.url.encodedPath == "/loop" }.map { it.url.parameters["n"]!!.toInt() }
        assertEquals(StreamBridge.MAX_REDIRECTS, hops.max(), "hops $hops, $error")
    }

    @Test
    fun ac19MpvNeverSeesUrlsOrSecrets() = test {
        val c = controller(logLevel = "trace").withRenderer()
        val log = java.util.concurrent.ConcurrentLinkedQueue<String>()
        c.handle.logListener = { level, prefix, text -> log += "$level [$prefix] $text" }
        val item = FixtureServer.item(FixtureServer.streams(headers = FixtureServer.ITEM_HEADERS))
        c.load(item, prefs.copy(subtitles = SubtitlePreference.Language("en")), playWhenReady = true)
        c.awaitStatus(PlaybackStatus.Ready)
        val properties = listOf("path", "stream-open-filename", "filename", "track-list")
            .associateWith { c.handle.getString(it).orEmpty() }
        c.setAudio(AudioPreference.Track(AudioTrackId("de.3")))
        c.state.first { it.current?.audioTrack == AudioTrackId("de.3") }
        c.setCodecPreference(tv.telvy.player.api.CodecPreference.Prefer(VideoCodec.VP9))
        c.state.first { it.status == PlaybackStatus.Ready && it.current?.codec == VideoCodec.VP9 }
        delay(1.seconds)
        val forbidden = listOf(
            FixtureServer.STREAM_HOST,
            FixtureServer.SUBTITLE_HOST,
            "videoplayback",
            "timedtext",
            FixtureServer.SIG,
            FixtureServer.POT,
            "FixtureUserAgent",
            "https://",
        )
        val haystack = properties.values + log
        forbidden.forEach { secret -> assertTrue(haystack.none { it.contains(secret) }, "mpv saw '$secret'") }
        assertTrue(properties.getValue("path").matches(Regex("telvy://v/\\d+")))
        assertTrue(log.size > 50, "log capture too small: ${log.size}")
    }

    @Test
    fun ac20CommandsAreFastCallbacksSurviveGcAndReleaseCleansUp() = test {
        val c = controller().withRenderer()
        val durations = mutableMapOf<String, Long>()
        fun timed(name: String, block: () -> Unit) {
            val t = System.nanoTime()
            block()
            durations[name] = maxOf(durations[name] ?: 0, (System.nanoTime() - t) / 1_000_000)
        }
        timed("load") { c.load(FixtureServer.item(), prefs, playWhenReady = true) }
        c.awaitStatus(PlaybackStatus.Ready)
        timed("pause") { c.pause() }
        timed("play") { c.play() }
        timed("seekTo") { c.seekTo(2.seconds) }
        timed("seekBy") { c.seekBy(1.seconds) }
        timed("setSpeed") { c.setSpeed(1.5f) }
        timed("setVolume") { c.setVolume(0.7f) }
        timed("setAudio") { c.setAudio(AudioPreference.Track(AudioTrackId("de.3"))) }
        timed("setSubtitles") { c.setSubtitles(SubtitlePreference.Track(SubtitleId("en:manual"))) }
        timed("setVideoQuality") { c.setVideoQuality(VideoQualityPreference.Auto()) }
        assertTrue(durations.values.all { it <= 50 }, "command durations (ms): $durations")

        // Callbacks are strongly referenced: GC during playback does not stop it.
        c.state.first { it.status == PlaybackStatus.Ready }
        val before = c.progress.value.position
        repeat(5) {
            System.gc()
            delay(200.milliseconds)
        }
        delay(1.seconds)
        assertTrue(c.progress.value.position > before, "playback stalled after GC")

        timed("stop") { c.stop() }
        assertTrue(durations.getValue("stop") <= 50)
        c.release()
        c.awaitReleased()
        assertTrue(c.handle.isDestroyed)
        assertFalse(c.handle.eventThreadAlive)
    }

    @Test
    fun ac20RepeatedCyclesDoNotLeakThreads() = test {
        fun liveThreads() = Thread.getAllStackTraces().keys.count { it.isAlive && it.name.startsWith("mpv") }
        repeat(3) { cycle() } // warm-up (decoder probe, pools)
        val baseline = liveThreads()
        repeat(50) { cycle() }
        delay(500.milliseconds)
        assertTrue(liveThreads() <= baseline, "mpv threads: $baseline → ${liveThreads()}")
    }

    private suspend fun cycle() {
        val c = requireRuntime().createController(
            server.client(),
            TestDispatchers,
            RenderMode.Software,
            "Telvy/Test",
            MpvOptions.Profile.Test,
        )
        c.attachRenderer()
        c.load(FixtureServer.item(), prefs, playWhenReady = false)
        c.awaitStatus(PlaybackStatus.Ready, PlaybackStatus.Error)
        c.release()
        c.awaitReleased()
    }

    @Test
    fun ac21LiveUsesMpvNetworkingWithoutItemHeaders() = test {
        val c = controller()
        // Loopback port 1: connection refused at once, so the test never reaches the network.
        val hls = "https://127.0.0.1:1/live/index.m3u8?sig=${FixtureServer.SIG}"
        val streams = StreamInfo(
            FixtureServer.videoId,
            emptyList(),
            emptyList(),
            emptyList(),
            hlsUrl = hls,
            dashUrl = null,
            requestHeaders = FixtureServer.ITEM_HEADERS,
        )
        val item =
            PlaybackItem(FixtureServer.videoId, streams, isLive = true, metadata = MediaMetadata("Live", null, null))
        c.load(item, prefs, playWhenReady = true)
        assertTrue(c.state.value.isLive)
        assertEquals("", c.handle.getString("http-header-fields"))
        assertEquals("protocol_whitelist=https,tls,tcp,crypto,hls", c.handle.getString("demuxer-lavf-o"))
        assertEquals("yes", c.handle.getString("tls-verify"))
        assertEquals("no", c.handle.getString("load-unsafe-playlists"))
        assertTrue(server.requests.isEmpty(), "live must not go through the Kotlin bridge")
        c.awaitStatus(PlaybackStatus.Error)
    }

    @Test
    fun ac21DashOnlyLiveIsUnsupportedWithoutTouchingTheNetwork() = test {
        val c = controller()
        val streams = StreamInfo(
            FixtureServer.videoId,
            emptyList(),
            emptyList(),
            emptyList(),
            hlsUrl = null,
            dashUrl = "https://127.0.0.1:1/live/manifest.mpd",
        )
        c.load(
            PlaybackItem(FixtureServer.videoId, streams, isLive = true, metadata = MediaMetadata("Live", null, null)),
            prefs
        )
        assertIs<PlayerError.UnsupportedFormat>(c.state.value.error)
        assertEquals(PlaybackStatus.Error, c.state.value.status)
    }

    @Test
    fun ac14AudioSwitchAfterRebufferStepDownKeepsTheSteppedDownVideo() = test {
        val c = controller().withRenderer()
        val vp9 = prefs.copy(codec = tv.telvy.player.api.CodecPreference.Prefer(VideoCodec.VP9))
        c.load(FixtureServer.item(), vp9, playWhenReady = true)
        c.state.first { it.status == PlaybackStatus.Ready && it.current?.height == 180 }
        c.stepDown(force = true) // > 3 rebuffers in 60 s → next candidate (spec §7 decision 7)
        c.state.first { it.status == PlaybackStatus.Ready && it.current?.height == 90 }
        delay(500.milliseconds)
        val videoPath = loadedPath(c)
        val statuses = mutableListOf<PlaybackStatus>()
        val watcher = scope.launch { c.state.collect { statuses += it.status } }
        c.setAudio(AudioPreference.Track(AudioTrackId("de.3")))
        c.state.first { it.current?.audioTrack == AudioTrackId("de.3") }
        c.setSubtitles(SubtitlePreference.Track(SubtitleId("en:manual")))
        c.state.first { it.current?.subtitle == SubtitleId("en:manual") }
        delay(500.milliseconds)
        watcher.cancel()
        assertEquals(videoPath, loadedPath(c), "audio/subtitle switch must not reload the video")
        assertEquals(90, c.state.value.current?.height)
        assertFalse(PlaybackStatus.Loading in statuses, statuses.toString())
    }

    @Test
    fun ac20ReleaseWaitsForTheTickerAndLeavesNoUsableHandle() = test {
        val c = controller().withRenderer()
        c.load(FixtureServer.item(), prefs, playWhenReady = true)
        c.awaitStatus(PlaybackStatus.Ready)
        // Hammer the release path while the ticker polls mpv every 200 ms.
        c.release()
        c.awaitReleased()
        assertTrue(c.handle.isDestroyed)
        assertEquals(null, c.handle.getDouble("time-pos"))
        assertTrue(c.handle.command("stop") < 0)
        delay(500.milliseconds) // a late ticker would crash the JVM here
    }

    @Test
    fun detachingASurfaceNeverBlocksTheCaller() = test {
        val c = controller()
        val renderer = c.attachRenderer().apply { setViewport(320, 180, fit = true) }
        c.load(FixtureServer.item(), prefs, playWhenReady = true)
        c.awaitStatus(PlaybackStatus.Ready)
        val start = System.nanoTime()
        c.renderHost.detachRenderer(renderer)
        val tookMs = (System.nanoTime() - start) / 1_000_000
        assertTrue(tookMs < 50, "detach took $tookMs ms on the caller thread")
        withTimeout(5.seconds) { while (renderer.path != null) delay(20.milliseconds) }
    }

    @Test
    fun softwarePathUsesCopyBackHwdec() = test {
        assertEquals("auto-safe", MpvOptions.hwdecFor(MpvOptions.Profile.Production, RenderPath.OpenGlReadback))
        assertEquals("auto-copy-safe", MpvOptions.hwdecFor(MpvOptions.Profile.Production, RenderPath.Software))
        assertEquals(null, MpvOptions.hwdecFor(MpvOptions.Profile.Test, RenderPath.Software))
        // RenderMode.Auto falling back to software (no GL) switches the Production default to copy-back.
        val c = requireRuntime().createController(
            httpClient = server.client(),
            dispatchers = TestDispatchers,
            renderMode = RenderMode.Auto,
            userAgent = "Telvy/Test",
            profile = MpvOptions.Profile.Production,
            glContextFactory = GlContextFactory { null },
        ).also { controllers += it }
        assertEquals("auto-safe", c.handle.getString("hwdec"))
        c.attachRenderer()
        withTimeout(5.seconds) { while (c.handle.getString("hwdec") != "auto-copy-safe") delay(20.milliseconds) }
        assertEquals(RenderPath.Software, c.diagnostics.value.renderPath)
    }

    @Test
    fun serverIgnoringRangeIsReadInBoundedChunks() = test {
        val bytes = FixtureServer.fixture("vp9-180p.webm")
        server.routes["/norange"] = {
            respond(bytes, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "${bytes.size}"))
        }
        val c = controller(chunk = 8 * 1024).withRenderer()
        c.load(itemWithVideoUrl("https://${FixtureServer.STREAM_HOST}/norange?sig=x"), prefs, playWhenReady = true)
        c.awaitStatus(PlaybackStatus.Ready)
        withTimeout(10.seconds) { c.progress.first { it.position >= 1.seconds } }
        assertEquals(null, c.state.value.error)
    }
}
