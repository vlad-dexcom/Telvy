@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class) // Telvy pins one Media3 version

package tv.telvy.player.media3

import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlaybackException
import tv.telvy.core.model.VideoCodec
import tv.telvy.player.api.DecoderCapabilities
import tv.telvy.player.api.DecoderSupport

/**
 * Recovery from a failed video decoder (spec §3.1 "Decoder recovery"), per loaded item. Some TV SoCs restart their
 * codec process on their own (e.g. the MediaTek Codec2 HAL dying while another app uses the hardware encoder), so a
 * first failure of a codec retries it; a second one excludes that codec and the selection runs again without it.
 */
internal class DecoderRecovery {
    enum class Action { Retry, Exclude, GiveUp }

    private val retried = mutableSetOf<VideoCodec>()
    private val excluded = mutableSetOf<VideoCodec>()

    fun reset() {
        retried.clear()
        excluded.clear()
    }

    /** Records a failure of [codec] and returns what to do; [Action.Exclude] has already excluded it. */
    fun onFailure(codec: VideoCodec): Action = when (codec) {
        in excluded -> Action.GiveUp
        in retried -> {
            excluded += codec
            Action.Exclude
        }
        else -> {
            retried += codec
            Action.Retry
        }
    }

    /** [decoders] with every excluded codec reported as [DecoderSupport.Unsupported]. */
    fun decoders(decoders: DecoderCapabilities): DecoderCapabilities = if (excluded.isEmpty()) {
        decoders
    } else {
        Excluding(decoders, excluded.toSet())
    }

    private class Excluding(
        private val delegate: DecoderCapabilities,
        private val excluded: Set<VideoCodec>,
    ) : DecoderCapabilities by delegate {
        override fun video(codec: VideoCodec, width: Int, height: Int, fps: Int, hdr: Boolean): DecoderSupport =
            if (codec in excluded) DecoderSupport.Unsupported else delegate.video(codec, width, height, fps, hdr)
    }
}

/** The video renderer's decoder failed to initialize or died while decoding (not a format the device lacks). */
internal fun PlaybackException.isVideoDecoderFailure(): Boolean =
    this is ExoPlaybackException && type == ExoPlaybackException.TYPE_RENDERER &&
        MimeTypes.isVideo(rendererFormat?.sampleMimeType) && errorCode in RecoverableCodes

private val RecoverableCodes = setOf(
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FAILED,
)
