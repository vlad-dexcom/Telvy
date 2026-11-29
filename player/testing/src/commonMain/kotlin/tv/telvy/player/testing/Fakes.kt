package tv.telvy.player.testing

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tv.telvy.core.model.Segment
import tv.telvy.core.model.VideoCodec
import tv.telvy.core.model.VideoId
import tv.telvy.player.api.DecoderCapabilities
import tv.telvy.player.api.DecoderSupport
import tv.telvy.player.api.DisplayMode
import tv.telvy.player.api.FrameRateController
import tv.telvy.player.api.SegmentProvider

public class FakeDecoderCapabilities(
    public var video: (VideoCodec, Int, Int, Int, Boolean) -> DecoderSupport =
        { _, _, _, _, _ -> DecoderSupport.Hardware },
    public var audio: (String) -> DecoderSupport = { DecoderSupport.Hardware },
) : DecoderCapabilities {
    override fun video(codec: VideoCodec, width: Int, height: Int, fps: Int, hdr: Boolean): DecoderSupport =
        video.invoke(codec, width, height, fps, hdr)

    override fun audio(codecName: String): DecoderSupport = audio.invoke(codecName)
}

/** Records switches; [switchTo] succeeds for supported modes and updates [currentMode]. */
public class FakeFrameRateController(
    modes: List<DisplayMode>,
    current: DisplayMode?,
    override val isSupported: Boolean = true,
) : FrameRateController {
    private val original = current
    private val current = MutableStateFlow(current)
    private val recorded = mutableListOf<DisplayMode>()

    override val currentMode: StateFlow<DisplayMode?> = this.current.asStateFlow()
    override val supportedModes: StateFlow<List<DisplayMode>> = MutableStateFlow(modes).asStateFlow()

    public val switches: List<DisplayMode> get() = recorded.toList()
    public var restoreCount: Int = 0
        private set

    override suspend fun switchTo(mode: DisplayMode): Boolean {
        recorded += mode
        current.value = mode
        return true
    }

    override suspend fun restore() {
        restoreCount++
        current.value = original
    }
}

/** Returns [segments] per video (empty if absent), or throws [failure] if set; counts calls in [calls]. */
public class FakeSegmentProvider(
    public var segments: Map<VideoId, List<Segment>> = emptyMap(),
    public var failure: Throwable? = null,
) : SegmentProvider {
    private val recorded = mutableListOf<VideoId>()
    public val calls: List<VideoId> get() = recorded.toList()

    override suspend fun segments(videoId: VideoId): List<Segment> {
        recorded += videoId
        failure?.let { throw it }
        return segments[videoId].orEmpty()
    }
}
