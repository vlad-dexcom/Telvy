package tv.telvy.player.media3

import android.media.MediaCrypto
import android.media.MediaFormat
import android.view.Surface
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowMediaCodec
import tv.telvy.core.model.StreamInfo
import tv.telvy.core.model.VideoCodec
import tv.telvy.player.api.CodecPreference
import tv.telvy.player.api.DecoderCapabilities
import tv.telvy.player.api.DecoderSupport
import tv.telvy.player.api.PlaybackItem
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerError
import tv.telvy.player.api.SelectionResult
import tv.telvy.player.api.StreamSelector
import java.nio.ByteBuffer
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Spec §3.1 "Decoder recovery" (regression: on a Philips/MediaTek TV the vendor Codec2 process died and every video
 * ended in "could not be decoded"): a failed video decoder is retried, then its codec is excluded.
 */
@RunWith(AndroidJUnit4::class)
class DecoderRecoveryTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val vp9First = PlaybackPreferences(
        allowSoftwareDecoding = true,
        codec = CodecPreference.Prefer(VideoCodec.VP9)
    )

    /** Fails `configure` for the first [failures] calls (the codec process restarting), then works. */
    private class FlakyCodec(private var failures: Int) : ShadowMediaCodec.CodecConfig.Codec {
        var configured = 0
            private set

        override fun process(input: ByteBuffer, output: ByteBuffer) {
            output.put(input)
        }

        override fun onConfigured(format: MediaFormat, surface: Surface?, crypto: MediaCrypto?, flags: Int) {
            configured++
            if (failures > 0) {
                failures--
                error("codec process died")
            }
        }
    }

    private fun replaceVp9(codec: FlakyCodec) = ShadowMediaCodec.addDecoder(
        ShadowMediaCodecConfig.CODEC_INFO_VP9.codecName,
        ShadowMediaCodec.CodecConfig(BUFFER_SIZE, BUFFER_SIZE, codec),
    )

    @Test
    fun aDecoderThatFailsOnceIsRetriedWithTheSameCodecAtThePosition() = runWithPlayer { h ->
        val vp9 = FlakyCodec(failures = 1)
        replaceVp9(vp9)
        val controller = h.newController()
        controller.load(Media3Fixtures.item(), vp9First, startPosition = 4.seconds, playWhenReady = false)
        val state = controller.awaitStatus(PlaybackStatus.Ready)
        assertNull(state.error)
        assertEquals(VideoCodec.VP9, state.current?.codec)
        assertTrue(vp9.configured >= 2, "configured ${vp9.configured}")
        assertTrue((controller.progress.value.position - 4.seconds).absoluteValue <= 100.milliseconds)
    }

    @Test
    fun aCodecThatFailsAgainIsExcludedAndAnotherCodecPlays() = runWithPlayer { h ->
        replaceVp9(FlakyCodec(failures = Int.MAX_VALUE))
        val controller = h.newController()
        controller.load(Media3Fixtures.item(), vp9First, startPosition = 4.seconds, playWhenReady = false)
        val state = controller.awaitStatus(PlaybackStatus.Ready)
        assertNull(state.error)
        assertEquals(VideoCodec.H264, state.current?.codec)
        assertEquals(listOf(VideoCodec.H264), state.tracks.codecs)
        assertTrue((controller.progress.value.position - 4.seconds).absoluteValue <= 100.milliseconds)
    }

    @Test
    fun theRecoveryBudgetIsPerLoad() = runWithPlayer { h ->
        replaceVp9(FlakyCodec(failures = Int.MAX_VALUE))
        val controller = h.newController()
        controller.load(Media3Fixtures.item(), vp9First, playWhenReady = false)
        assertEquals(VideoCodec.H264, controller.awaitStatus(PlaybackStatus.Ready).current?.codec)
        val vp9 = FlakyCodec(failures = 0)
        replaceVp9(vp9)
        controller.load(Media3Fixtures.item(), vp9First, playWhenReady = false)
        assertEquals(VideoCodec.VP9, controller.awaitStatus(PlaybackStatus.Ready).current?.codec)
    }

    @Test
    fun aLiveItemIsNotRecoveredAndReportsDecoder() = runWithPlayer { h ->
        val avc = FlakyCodec(failures = Int.MAX_VALUE)
        ShadowMediaCodec.addDecoder(
            ShadowMediaCodecConfig.CODEC_INFO_AVC.codecName,
            ShadowMediaCodec.CodecConfig(BUFFER_SIZE, BUFFER_SIZE, avc),
        )
        h.upstream.routes[LIVE_PLAYLIST] = Route.Bytes(livePlaylist().toByteArray())
        var selections = 0
        // StreamSelector leaves a live selection without a codec; give it one so only the isLive guard stops recovery.
        val controller = h.newController { item, prefs, decoders ->
            selections++
            val result = assertIs<SelectionResult.Success>(StreamSelector.select(item, prefs, decoders))
            SelectionResult.Success(result.selection.copy(codec = VideoCodec.H264))
        }
        val live = PlaybackItem(
            videoId = Media3Fixtures.videoId,
            streams = StreamInfo(Media3Fixtures.videoId, emptyList(), emptyList(), emptyList(), LIVE_PLAYLIST, null),
            isLive = true,
            metadata = Media3Fixtures.metadata,
        )
        controller.load(live, vp9First, playWhenReady = false)
        val error = controller.awaitStatus(PlaybackStatus.Error).error!!
        assertIs<PlayerError.Decoder>(error, error.detail)
        assertEquals(1, selections, "no re-selection")
        assertEquals(1, avc.configured, "no retry")
    }

    /** A live (no ENDLIST) HLS media playlist with the fMP4 H.264 fixture as its only segment. */
    private fun livePlaylist(): String {
        val file = Media3Fixtures.videoFiles.first { it.codec == VideoCodec.H264 }
        val url = Media3Fixtures.url(file.file)
        val size = Media3Fixtures.resource(file.file).size
        val init = Media3Fixtures.video(file).initRange!!
        val segment = size - init.last - 1
        return """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-TARGETDURATION:12
            #EXT-X-MEDIA-SEQUENCE:0
            #EXT-X-MAP:URI="$url",BYTERANGE="${init.last + 1}@0"
            #EXTINF:12.0,
            #EXT-X-BYTERANGE:$segment@${init.last + 1}
            $url
        """.trimIndent() + "\n"
    }

    @Test
    fun policyRetriesThenExcludesThenGivesUp() {
        val recovery = DecoderRecovery()
        val all = object : DecoderCapabilities {
            override fun video(codec: VideoCodec, width: Int, height: Int, fps: Int, hdr: Boolean) =
                DecoderSupport.Hardware

            override fun audio(codecName: String) = DecoderSupport.Hardware
        }
        assertSame(all, recovery.decoders(all))
        assertEquals(DecoderRecovery.Action.Retry, recovery.onFailure(VideoCodec.AV1))
        assertEquals(DecoderSupport.Hardware, recovery.decoders(all).video(VideoCodec.AV1, 3840, 2160, 30, false))
        assertEquals(DecoderRecovery.Action.Exclude, recovery.onFailure(VideoCodec.AV1))
        assertEquals(DecoderSupport.Unsupported, recovery.decoders(all).video(VideoCodec.AV1, 3840, 2160, 30, false))
        assertEquals(DecoderSupport.Hardware, recovery.decoders(all).video(VideoCodec.VP9, 3840, 2160, 30, false))
        assertEquals(DecoderSupport.Hardware, recovery.decoders(all).audio("opus"))
        assertEquals(DecoderRecovery.Action.GiveUp, recovery.onFailure(VideoCodec.AV1))
        assertEquals(DecoderRecovery.Action.Retry, recovery.onFailure(VideoCodec.VP9))
        recovery.reset()
        assertSame(all, recovery.decoders(all))
        assertEquals(DecoderRecovery.Action.Retry, recovery.onFailure(VideoCodec.AV1))
    }

    private companion object {
        const val BUFFER_SIZE = 150_000
        val LIVE_PLAYLIST = "https://${Media3Fixtures.STREAM_HOST}/api/manifest/hls_playlist/live.m3u8"
    }
}
