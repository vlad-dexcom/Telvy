package tv.telvy.player.media3

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.os.Build
import android.view.Display
import tv.telvy.core.model.VideoCodec
import tv.telvy.player.api.DecoderCapabilities
import tv.telvy.player.api.DecoderKind
import tv.telvy.player.api.DecoderSupport
import java.util.concurrent.ConcurrentHashMap

internal const val MimeAv1 = "video/av01"
internal const val MimeVp9 = "video/x-vnd.on2.vp9"
internal const val MimeH264 = "video/avc"
internal const val MimeOpus = "audio/opus"
internal const val MimeAac = "audio/mp4a-latm"

internal fun VideoCodec.mimeType(): String = when (this) {
    VideoCodec.AV1 -> MimeAv1
    VideoCodec.VP9 -> MimeVp9
    VideoCodec.H264 -> MimeH264
}

internal fun audioMimeType(codecName: String): String? = when {
    codecName.equals("opus", ignoreCase = true) -> MimeOpus
    codecName.startsWith("mp4a.", ignoreCase = true) -> MimeAac
    else -> null
}

/**
 * Software/hardware classification shared by [MediaCodecDecoderCapabilities], [TelvyMediaCodecSelector] and
 * `CurrentFormat.decoder` (spec §3.3): API 29+ `isHardwareAccelerated` when known, otherwise (API 28 or unknown
 * decoder) the name heuristic.
 */
internal object DecoderClassifier {
    private val SOFTWARE_PREFIXES = listOf("omx.google.", "c2.android.", "c2.google.")

    fun isSoftware(name: String, hardwareAccelerated: Boolean?, sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        if (sdkInt >= Build.VERSION_CODES.Q && hardwareAccelerated != null) {
            !hardwareAccelerated
        } else {
            isSoftwareByName(name)
        }

    fun isSoftwareByName(name: String): Boolean {
        val lower = name.lowercase()
        return SOFTWARE_PREFIXES.any { lower.startsWith(it) } || "ffmpeg" in lower || ".sw." in lower
    }

    fun isSoftware(info: MediaCodecInfo): Boolean =
        isSoftware(info.name, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.isHardwareAccelerated else null)

    /** Kind of an initialized decoder, looked up by name in [MediaCodecList] (API 29+). */
    fun kindOf(name: String?, codecInfos: () -> List<MediaCodecInfo>): DecoderKind {
        if (name == null) return DecoderKind.Unknown
        val info = codecInfos().firstOrNull { it.name == name }
        val software = if (info != null) isSoftware(info) else isSoftwareByName(name)
        return if (software) DecoderKind.Software else DecoderKind.Hardware
    }
}

internal fun platformDecoders(): List<MediaCodecInfo> =
    MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }

/**
 * MediaCodecList-backed [DecoderCapabilities] (spec §3.3). Results are cached per argument tuple, so repeated calls
 * are cheap and pure as player-api §3.3 requires.
 */
public class MediaCodecDecoderCapabilities internal constructor(
    private val codecInfos: () -> List<MediaCodecInfo>,
    private val displaySupportsHdr: () -> Boolean,
) : DecoderCapabilities {
    public constructor(context: Context) : this(
        codecInfos = ::platformDecoders,
        displaySupportsHdr = { defaultDisplaySupportsHdr(context.applicationContext) },
    )

    private data class VideoKey(val codec: VideoCodec, val width: Int, val height: Int, val fps: Int, val hdr: Boolean)

    private val videoCache = ConcurrentHashMap<VideoKey, DecoderSupport>()
    private val audioCache = ConcurrentHashMap<String, DecoderSupport>()

    override fun video(codec: VideoCodec, width: Int, height: Int, fps: Int, hdr: Boolean): DecoderSupport =
        videoCache.getOrPut(VideoKey(codec, width, height, fps, hdr)) { queryVideo(codec, width, height, fps, hdr) }

    override fun audio(codecName: String): DecoderSupport = audioCache.getOrPut(codecName) {
        val mime = audioMimeType(codecName) ?: return@getOrPut DecoderSupport.Unsupported
        classify(codecInfos().filter { it.supports(mime) })
    }

    private fun queryVideo(codec: VideoCodec, width: Int, height: Int, fps: Int, hdr: Boolean): DecoderSupport {
        val mime = codec.mimeType()
        val qualifying = codecInfos().filter { info ->
            info.supports(mime) && runCatching {
                val capabilities = info.getCapabilitiesForType(mime)
                val sizeAndRate = capabilities.videoCapabilities
                    ?.areSizeAndRateSupported(width, height, fps.toDouble()) == true
                sizeAndRate && (!hdr || capabilities.profileLevels.any { it.profile in hdrProfiles(codec) })
            }.getOrDefault(false)
        }
        if (hdr && (qualifying.isEmpty() || !displaySupportsHdr())) return DecoderSupport.Unsupported
        return classify(qualifying)
    }

    private fun classify(qualifying: List<MediaCodecInfo>): DecoderSupport = when {
        qualifying.any { !DecoderClassifier.isSoftware(it) } -> DecoderSupport.Hardware
        qualifying.isNotEmpty() -> DecoderSupport.Software
        else -> DecoderSupport.Unsupported
    }

    private fun MediaCodecInfo.supports(mime: String): Boolean =
        supportedTypes.any { it.equals(mime, ignoreCase = true) }

    // The HDR10+ constants are API 29 fields inlined as ints; an API 28 decoder simply never advertises them.
    @SuppressLint("InlinedApi")
    private fun hdrProfiles(codec: VideoCodec): Set<Int> = when (codec) {
        VideoCodec.VP9 -> setOf(CodecProfileLevel.VP9Profile2HDR, CodecProfileLevel.VP9Profile2HDR10Plus)
        VideoCodec.AV1 -> setOf(CodecProfileLevel.AV1ProfileMain10HDR10, CodecProfileLevel.AV1ProfileMain10HDR10Plus)
        VideoCodec.H264 -> emptySet()
    }
}

/** HDR10 or HLG on the default display: API 34+ from the active mode, older from the deprecated HdrCapabilities. */
internal fun defaultDisplaySupportsHdr(context: Context): Boolean {
    val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        ?: return false
    val types = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        display.mode.supportedHdrTypes
    } else {
        legacyHdrTypes(display)
    }
    return types.any { it == Display.HdrCapabilities.HDR_TYPE_HDR10 || it == Display.HdrCapabilities.HDR_TYPE_HLG }
}

@Suppress("DEPRECATION") // Display.getHdrCapabilities is the only source below API 34 (replaced by Mode types).
private fun legacyHdrTypes(display: Display): IntArray = display.hdrCapabilities?.supportedHdrTypes ?: IntArray(0)
