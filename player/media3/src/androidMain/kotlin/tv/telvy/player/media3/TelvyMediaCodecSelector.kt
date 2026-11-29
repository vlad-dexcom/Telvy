@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class) // Telvy pins one Media3 version

package tv.telvy.player.media3

import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * TV renderer guard (spec §3.3, AC-12): on TV, software AV1/VP9 decoders are never offered, so neither decoder
 * fallback nor a selection bug can start them on a TV SoC. H.264 and audio decoders are not filtered.
 */
internal class TelvyMediaCodecSelector(
    private val isTv: Boolean,
    private val delegate: MediaCodecSelector = MediaCodecSelector.DEFAULT,
) : MediaCodecSelector {
    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
    ): List<MediaCodecInfo> {
        val infos = delegate.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
        if (!isTv || mimeType !in GUARDED) return infos
        return infos.filter { !DecoderClassifier.isSoftware(it.name, it.hardwareAccelerated) }
    }

    private companion object {
        val GUARDED = setOf(MimeAv1, MimeVp9)
    }
}
