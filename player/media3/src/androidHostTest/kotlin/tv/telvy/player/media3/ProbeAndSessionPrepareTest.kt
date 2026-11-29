package tv.telvy.player.media3

import android.net.Uri
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tv.telvy.player.api.AudioPreference
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerEvent
import tv.telvy.player.api.PlayerState
import tv.telvy.player.api.SubtitlePreference
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Review fixes around the duration probe (spec §3.1/§8; AC-1, AC-3, AC-6) and session `prepare` routing (AC-23).
 * Tests that look at the probing window start the looper pump only after acting, so the probe result (posted to
 * the main looper) cannot land in between.
 */
@RunWith(AndroidJUnit4::class)
class ProbeAndSessionPrepareTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val prefs = PlaybackPreferences(allowSoftwareDecoding = true)
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun waitRealTime(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "condition not met in 5 s" }
            Thread.sleep(5)
        }
    }

    @Test
    fun ac3OversizedIndexRangeIsNotReadAndFallsBackToProgressive() = runWithPlayer { h ->
        val audio = Media3Fixtures.audio("en").copy(indexRange = 0L..MaxProbeBytes)
        val item = Media3Fixtures.item(audio = listOf(audio))
        assertNull(probeDuration(StreamDataSource.Factory(h.upstream, { item }), audio))
        assertTrue(h.upstream.requests.isEmpty(), "nothing requested")
        val controller = h.newController()
        controller.load(item, prefs, playWhenReady = false)
        controller.awaitStatus(PlaybackStatus.Ready)
        assertIs<ProgressiveMediaSource>(controller.lastSource!!.children().first())
    }

    @Test
    fun ac3StreamInfoDurationIsUsedWithoutProbing() = runWithPlayer { h ->
        val controller = h.newController()
        controller.load(Media3Fixtures.item(duration = 12.seconds), prefs, playWhenReady = false)
        assertFalse(controller.isProbing)
        controller.awaitStatus(PlaybackStatus.Ready)
        assertEquals("PT12.000S", Mpd(h.manifests.single()).root.getAttribute("mediaPresentationDuration"))
        assertEquals(12.seconds, controller.progress.value.duration)
    }

    @Test
    fun ac6StaleProbeIsCancelledAndFreesTheProbeThread() = runTest {
        val h = PlayerHarness()
        try {
            val hang = Route.Hang()
            h.upstream.routes[Media3Fixtures.url("audio_en.m4a")] = hang
            val controller = h.newController()
            controller.load(Media3Fixtures.item(), prefs, playWhenReady = false)
            waitRealTime { h.upstream.requests.isNotEmpty() }
            controller.stop()
            waitRealTime { hang.interrupted }
            // The probe thread is free again: the next item probes, prepares and becomes ready.
            Media3Fixtures.install(h.upstream)
            h.startPump(this)
            controller.load(Media3Fixtures.item(), prefs, playWhenReady = false)
            controller.awaitStatus(PlaybackStatus.Ready)
            assertIs<DashMediaSource>(controller.lastSource!!.children().first())
        } finally {
            h.release()
        }
    }

    @Test
    fun ac6CommandsDuringTheProbeKeepTheStartPosition() = runTest {
        val h = PlayerHarness()
        try {
            val controller = h.newController()
            controller.load(Media3Fixtures.item(), prefs, startPosition = 4.seconds, playWhenReady = false)
            assertTrue(controller.isProbing)
            controller.setAudio(AudioPreference.Language("de"))
            assertEquals(4.seconds, controller.progress.value.position)
            controller.seekBy(1.seconds)
            assertEquals(5.seconds, controller.progress.value.position)
            controller.setSubtitles(SubtitlePreference.Language("en"))
            assertEquals(5.seconds, controller.progress.value.position)
            h.startPump(this)
            controller.awaitStatus(PlaybackStatus.Ready)
            assertTrue((controller.progress.value.position - 5.seconds).absoluteValue <= 100.milliseconds)
        } finally {
            h.release()
        }
    }

    @Test
    fun ac23SessionPlayDuringTheProbeDoesNotEndTheItem() = runTest {
        val h = PlayerHarness()
        try {
            val controller = h.newController()
            val session = Media3MediaSession(context, controller, null)
            val states = mutableListOf<PlayerState>()
            val events = mutableListOf<PlayerEvent>()
            backgroundScope.launch { controller.state.toList(states) }
            backgroundScope.launch { controller.events.toList(events) }
            controller.load(Media3Fixtures.item(), prefs, playWhenReady = false)
            assertTrue(controller.isProbing)
            // What Media3 does for a "play" on an idle player.
            session.session.player.prepare()
            session.session.player.play()
            h.startPump(this)
            controller.state.first { it.isPlaying }
            assertTrue(states.none { it.status == PlaybackStatus.Ended }, "spurious Ended")
            assertTrue(events.none { it is PlayerEvent.ItemEnded }, "spurious ItemEnded")
            controller.pause()
            session.close()
        } finally {
            h.release()
        }
    }

    @Test
    fun ac23SessionPlayAfterAnErrorRetriesThroughTheController() = runWithPlayer { h ->
        val controller = h.newController()
        val session = Media3MediaSession(context, controller, null)
        controller.load(Media3Fixtures.item(), prefs, startPosition = 3.seconds, playWhenReady = false)
        controller.awaitStatus(PlaybackStatus.Ready)
        h.fail()
        controller.setVideoQuality(prefs.quality)
        controller.awaitStatus(PlaybackStatus.Error)
        h.heal()
        session.session.player.prepare()
        session.session.player.play()
        val state = controller.state.first { it.isPlaying }
        assertNull(state.error)
        assertTrue((controller.progress.value.position - 3.seconds).absoluteValue <= 1.seconds)
        controller.pause()
        session.close()
    }

    @Test
    fun ac3ControlCharactersInAUrlFallBackToProgressive() = runWithPlayer { h ->
        val file = Media3Fixtures.videoFiles.first()
        val url = Media3Fixtures.url(file.file) + "&x=\u0001"
        assertFailsWith<IllegalArgumentException> { xml(url) }
        h.upstream.routes[url] = Route.Bytes(Media3Fixtures.resource(file.file))
        val video = Media3Fixtures.videoFiles.map {
            if (it == file) Media3Fixtures.video(it, url = url) else Media3Fixtures.video(it)
        }
        val controller = h.newController()
        controller.load(Media3Fixtures.item(video = video), prefs, playWhenReady = false)
        controller.awaitStatus(PlaybackStatus.Ready)
        assertTrue(h.manifests.isEmpty())
        assertEquals(Uri.parse(url).toString(), controller.lastSource!!.children().first().uri())
    }
}
