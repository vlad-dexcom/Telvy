package tv.telvy.player.media3

import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tv.telvy.core.model.VideoCodec
import tv.telvy.player.api.DecoderKind
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.SubtitleCue
import tv.telvy.player.api.SubtitlePreference
import tv.telvy.player.api.audioTrackId
import tv.telvy.player.api.subtitleId
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** AC-8 (transport coverage), AC-13 (rendered format), AC-19 (cues). */
@RunWith(AndroidJUnit4::class)
class PlaybackTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val prefs = PlaybackPreferences(allowSoftwareDecoding = true, subtitles = SubtitlePreference.Language("en"))

    @Test
    fun ac8AllMediaAndArtworkRequestsGoThroughStreamDataSource() = runWithPlayer { h ->
        val controller = h.newController()
        val session = Media3MediaSession(ApplicationProvider.getApplicationContext(), controller, null)
        controller.load(Media3Fixtures.item(), prefs, playWhenReady = true)
        controller.awaitStatus(PlaybackStatus.Ready)
        controller.progress.first { it.position >= 2.seconds }
        // Show the session artwork the way a system controller does (session bitmap loader, item metadata).
        val bitmap = session.session.bitmapLoader.loadBitmapFromMetadata(controller.exoPlayer.mediaMetadata)
        assertNotNull(bitmap).get(10, TimeUnit.SECONDS)
        val urls = h.requests.map { it.url }.toSet()
        val selected = controller.lastSource!!.children()
        assertTrue(Media3Fixtures.url("vp9_240.webm") in urls || Media3Fixtures.url("vp9_144.webm") in urls, "video")
        assertTrue(Media3Fixtures.url("audio_en.m4a") in urls, "audio")
        assertTrue(Media3Fixtures.subtitleUrl in urls, "subtitle")
        assertTrue(Media3Fixtures.artworkUrl in urls, "artwork")
        assertEquals(2, selected.size)
        // Everything the upstream saw came through StreamDataSource (recorded hop by hop).
        // (Loads run on several threads, so compare as multisets.)
        assertEquals(h.upstream.requests.map { it.first }.sorted(), h.requests.map { it.url }.sorted())
        controller.pause()
        session.close()
    }

    @Test
    fun ac13CurrentFormatReportsTheRenderedStream() = runWithPlayer { h ->
        val controller = h.newController()
        val decoderNames = mutableListOf<String>()
        controller.exoPlayer.addAnalyticsListener(
            object : AnalyticsListener {
                override fun onVideoDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long,
                ) {
                    decoderNames += decoderName
                }
            },
        )
        val item = Media3Fixtures.item()
        controller.load(item, prefs, playWhenReady = false)
        val state = controller.state.first {
            it.status == PlaybackStatus.Ready && it.current?.decoder != DecoderKind.Unknown
        }
        val current = assertNotNull(state.current)
        assertEquals(VideoCodec.VP9, current.codec)
        assertTrue(current.height in setOf(144, 240))
        assertEquals(current.height * 16 / 9 / 2 * 2, current.width)
        assertEquals(25f, current.frameRate)
        assertFalse(current.isHdr)
        val expected = DecoderClassifier.kindOf(decoderNames.last(), ::platformDecoders)
        assertEquals(expected, current.decoder)
        assertEquals(Media3Fixtures.audio("en").audioTrackId, current.audioTrack)
        assertEquals(Media3Fixtures.subtitle().subtitleId, current.subtitle)
    }

    @Test
    fun ac13IsHdrOnlyForPqAndHlgTransfers() {
        fun format(transfer: Int?) = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_VP9)
            .setColorInfo(transfer?.let { ColorInfo.Builder().setColorTransfer(it).build() })
            .build()
        assertTrue(format(C.COLOR_TRANSFER_ST2084).isHdr())
        assertTrue(format(C.COLOR_TRANSFER_HLG).isHdr())
        assertFalse(format(C.COLOR_TRANSFER_SDR).isHdr())
        assertFalse(format(null).isHdr())
        assertEquals(VideoCodec.VP9, format(null).videoCodec())
    }

    @Test
    fun ac19CuesFollowTheWebVttTimeline() = runWithPlayer { h ->
        val controller = h.newController()
        controller.load(Media3Fixtures.item(), prefs, playWhenReady = true)
        controller.cues.first { it == listOf(SubtitleCue("First cue")) }
        assertTrue(controller.progress.value.position in 900.milliseconds..2600.milliseconds)
        controller.cues.first { it.isEmpty() }
        assertTrue(controller.progress.value.position in 2400.milliseconds..4100.milliseconds)
        controller.cues.first { it == listOf(SubtitleCue("Second cue\nsecond line")) }
        assertTrue(controller.progress.value.position in 3900.milliseconds..5600.milliseconds)
        controller.setSubtitles(SubtitlePreference.Off)
        assertEquals(emptyList(), controller.cues.value)
        controller.setSubtitles(SubtitlePreference.Language("en"))
        controller.seekTo(4.5.seconds)
        controller.cues.first { it.isNotEmpty() }
        controller.stop()
        assertEquals(emptyList(), controller.cues.value)
    }
}
