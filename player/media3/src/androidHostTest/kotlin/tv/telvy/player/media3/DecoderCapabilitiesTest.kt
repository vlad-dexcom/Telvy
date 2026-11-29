package tv.telvy.player.media3

import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaFormat
import android.view.Display
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodecList
import org.robolectric.util.ReflectionHelpers
import tv.telvy.core.model.VideoCodec
import tv.telvy.player.api.DecoderSupport
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.SelectionResult
import tv.telvy.player.api.StreamSelector
import tv.telvy.player.testing.PlayerFixtures
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo as Media3CodecInfo

private const val BLOCK = 16

/**
 * A decoder as MediaCodecList reports it. Video decoders get platform-style limits (size, block and frame-rate
 * ranges) up to [maxWidth]×[maxHeight] at 60 fps, plus a high level for every listed profile.
 */
@Suppress("LongParameterList") // mirrors what a codec advertises
private fun decoder(
    name: String,
    mime: String,
    hardware: Boolean,
    maxWidth: Int = 1920,
    maxHeight: Int = 1080,
    profiles: IntArray = IntArray(0),
): MediaCodecInfo {
    val video = mime.startsWith("video/")
    val format = MediaFormat().apply {
        setString(MediaFormat.KEY_MIME, mime)
        if (video) {
            val alignedWidth = (maxWidth + BLOCK - 1) / BLOCK * BLOCK
            val alignedHeight = (maxHeight + BLOCK - 1) / BLOCK * BLOCK
            val blocks = alignedWidth / BLOCK * (alignedHeight / BLOCK)
            setString("size-range", "16x16-${alignedWidth}x$alignedHeight")
            setString("block-size", "${BLOCK}x$BLOCK")
            setString("alignment", "2x2")
            setString("block-count-range", "1-$blocks")
            setString("blocks-per-second-range", "1-${blocks * 60}")
            setString("frame-rate-range", "1-60")
        }
    }
    val level = when (mime) {
        MimeVp9 -> CodecProfileLevel.VP9Level62
        MimeAv1 -> CodecProfileLevel.AV1Level73
        MimeH264 -> CodecProfileLevel.AVCLevel62
        else -> 0
    }
    val base = when (mime) {
        MimeVp9 -> intArrayOf(CodecProfileLevel.VP9Profile0)
        MimeAv1 -> intArrayOf(CodecProfileLevel.AV1ProfileMain8)
        MimeH264 -> intArrayOf(CodecProfileLevel.AVCProfileHigh)
        else -> IntArray(0)
    }
    val capabilities = MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
        .setMediaFormat(format)
        .setProfileLevels(
            (base + profiles).map {
                CodecProfileLevel().apply {
                    profile = it
                    this.level = level
                }
            }.toTypedArray()
        )
        .apply { if (video) setColorFormats(intArrayOf(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)) }
        .build()
    return MediaCodecInfoBuilder.newBuilder()
        .setName(name)
        .setIsHardwareAccelerated(hardware)
        .setIsSoftwareOnly(!hardware)
        .setCapabilities(capabilities)
        .build()
}

/** AC-10, AC-11 (API 28 name heuristic and API 34 isHardwareAccelerated / Mode HDR types). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [28, 34])
class DecoderCapabilitiesTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun capabilities() = MediaCodecDecoderCapabilities(context)

    // On API 28 only the name tells hardware from software; on 34 the flag does (names chosen to disagree there).
    private val hardwareName get() = if (sdk() >= 29) "c2.android.vp9.decoder" else "OMX.amlogic.vp9.decoder"
    private val softwareName get() = if (sdk() >= 29) "OMX.amlogic.vp9.decoder.sw" else "c2.android.vp9.decoder"

    private fun sdk() = android.os.Build.VERSION.SDK_INT

    @Test
    fun ac10HardwareDecoderIsHardware() {
        ShadowMediaCodecList.addCodec(decoder(hardwareName, MimeVp9, hardware = true))
        assertEquals(DecoderSupport.Hardware, capabilities().video(VideoCodec.VP9, 1920, 1080, 30, hdr = false))
    }

    @Test
    fun ac10OnlySoftwareDecodersIsSoftware() {
        ShadowMediaCodecList.addCodec(decoder(softwareName, MimeVp9, hardware = false))
        ShadowMediaCodecList.addCodec(decoder("OMX.google.vp9.decoder", MimeVp9, hardware = false))
        assertEquals(DecoderSupport.Software, capabilities().video(VideoCodec.VP9, 1280, 720, 30, hdr = false))
    }

    @Test
    fun ac10NoDecoderOrUnsupportedSizeIsUnsupported() {
        ShadowMediaCodecList.addCodec(decoder(hardwareName, MimeVp9, hardware = true))
        val caps = capabilities()
        assertEquals(DecoderSupport.Unsupported, caps.video(VideoCodec.AV1, 1920, 1080, 30, hdr = false))
        assertEquals(DecoderSupport.Unsupported, caps.video(VideoCodec.VP9, 3840, 2160, 60, hdr = false))
    }

    @Test
    fun ac10AudioMapsCodecNamesToMimeTypes() {
        ShadowMediaCodecList.addCodec(decoder("c2.android.opus.decoder", MimeOpus, hardware = false))
        ShadowMediaCodecList.addCodec(decoder("OMX.vendor.aac.decoder", MimeAac, hardware = true))
        val caps = capabilities()
        assertEquals(DecoderSupport.Software, caps.audio("opus"))
        assertEquals(DecoderSupport.Hardware, caps.audio("mp4a.40.2"))
        assertEquals(DecoderSupport.Unsupported, caps.audio("ec-3"))
        assertEquals(DecoderSupport.Unsupported, caps.audio("vorbis"))
    }

    @Test
    fun ac10ResultsAreCachedPerArgumentTuple() {
        var queries = 0
        val infos =
            listOf(decoder(hardwareName, MimeVp9, hardware = true), decoder("OMX.google.aac.decoder", MimeAac, false))
        val caps = MediaCodecDecoderCapabilities({
            queries++
            infos
        }, { false })
        repeat(3) { caps.video(VideoCodec.VP9, 1920, 1080, 30, hdr = false) }
        repeat(3) { caps.audio("mp4a.40.2") }
        assertEquals(2, queries)
        caps.video(VideoCodec.VP9, 1280, 720, 30, hdr = false)
        assertEquals(3, queries)
    }

    @Test
    fun ac11HdrNeedsTheDecoderProfileAndAnHdrDisplay() {
        val hdrProfile = CodecProfileLevel.VP9Profile2HDR
        ShadowMediaCodecList.addCodec(
            decoder(hardwareName, MimeVp9, hardware = true, profiles = intArrayOf(hdrProfile))
        )
        ShadowMediaCodecList.addCodec(
            decoder(
                "OMX.vendor.av1.decoder",
                MimeAv1,
                hardware = true,
                profiles = intArrayOf(CodecProfileLevel.AV1ProfileMain10)
            ),
        )
        ShadowMediaCodecList.addCodec(decoder("OMX.vendor.aac.decoder", MimeAac, hardware = true))
        ShadowMediaCodecList.addCodec(decoder("OMX.vendor.opus.decoder", MimeOpus, hardware = true))
        // SDR display: HDR-capable decoder is still Unsupported for HDR.
        DisplayShadows.setHdrTypes()
        assertEquals(DecoderSupport.Unsupported, capabilities().video(VideoCodec.VP9, 1920, 1080, 30, hdr = true))
        val sdrSelection = StreamSelector.select(
            PlayerFixtures.vodItem(),
            PlaybackPreferences(allowSoftwareDecoding = false, preferHdr = true),
            capabilities(),
        ) as SelectionResult.Success
        assertTrue(sdrSelection.selection.video.none { it.isHdr })

        DisplayShadows.setHdrTypes(Display.HdrCapabilities.HDR_TYPE_HDR10)
        assertEquals(DecoderSupport.Hardware, capabilities().video(VideoCodec.VP9, 1920, 1080, 30, hdr = true))
        // AV1 decoder without an HDR profile.
        assertEquals(DecoderSupport.Unsupported, capabilities().video(VideoCodec.AV1, 1920, 1080, 30, hdr = true))
        // H.264 is never HDR.
        assertEquals(DecoderSupport.Unsupported, capabilities().video(VideoCodec.H264, 1920, 1080, 30, hdr = true))

        DisplayShadows.setHdrTypes(Display.HdrCapabilities.HDR_TYPE_HLG)
        assertEquals(DecoderSupport.Hardware, capabilities().video(VideoCodec.VP9, 1920, 1080, 30, hdr = true))
        DisplayShadows.setHdrTypes(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION)
        assertEquals(DecoderSupport.Unsupported, capabilities().video(VideoCodec.VP9, 1920, 1080, 30, hdr = true))
    }
}

/** AC-12: the TV renderer guard and the renderers factory. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [28, 34])
class TelvyMediaCodecSelectorTest {
    private fun info(name: String, mime: String, hardware: Boolean) =
        Media3CodecInfo.newInstance(name, mime, mime, null, hardware, !hardware, hardware, false, false)

    private val all = mapOf(
        MimeAv1 to listOf(info("c2.android.av1.decoder", MimeAv1, false), info("c2.vendor.av1.decoder", MimeAv1, true)),
        MimeVp9 to listOf(
            info("OMX.google.vp9.decoder", MimeVp9, false),
            info("OMX.vendor.vp9.decoder", MimeVp9, true),
        ),
        MimeH264 to listOf(info("c2.android.avc.decoder", MimeH264, false)),
        MimeOpus to listOf(info("c2.android.opus.decoder", MimeOpus, false)),
    )
    private val delegate = MediaCodecSelector { mime, _, _ -> all[mime].orEmpty() }

    private fun names(isTv: Boolean, mime: String, secure: Boolean = false) =
        TelvyMediaCodecSelector(isTv, delegate).getDecoderInfos(mime, secure, false).map { it.name }

    @Test
    fun ac12TvNeverOffersSoftwareAv1OrVp9() {
        listOf(false, true).forEach { secure ->
            assertEquals(listOf("c2.vendor.av1.decoder"), names(true, MimeAv1, secure))
            assertEquals(listOf("OMX.vendor.vp9.decoder"), names(true, MimeVp9, secure))
        }
        assertEquals(listOf("c2.android.avc.decoder"), names(true, MimeH264))
        assertEquals(listOf("c2.android.opus.decoder"), names(true, MimeOpus))
    }

    @Test
    fun ac12PhonesKeepSoftwareDecoders() {
        assertEquals(all.getValue(MimeAv1).map { it.name }, names(false, MimeAv1))
        assertEquals(all.getValue(MimeVp9).map { it.name }, names(false, MimeVp9))
    }

    @Test
    fun ac12RenderersFactoryHasNoExtensionsAndTheGuard() {
        val factory = createRenderersFactory(ApplicationProvider.getApplicationContext(), Media3Config(isTv = true))
        assertEquals(
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF,
            ReflectionHelpers.getField<Int>(factory, "extensionRendererMode"),
        )
        assertTrue(ReflectionHelpers.getField<Any>(factory, "mediaCodecSelector") is TelvyMediaCodecSelector)
        assertFalse(ReflectionHelpers.getField<Boolean>(factory, "enableDecoderFallback").not())
    }
}
