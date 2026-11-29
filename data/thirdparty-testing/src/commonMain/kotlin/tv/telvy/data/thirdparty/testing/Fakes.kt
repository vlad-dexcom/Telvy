package tv.telvy.data.thirdparty.testing

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tv.telvy.core.model.Segment
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.model.VideoId
import tv.telvy.data.thirdparty.api.BrandingSource
import tv.telvy.data.thirdparty.api.BrandingThumbnail
import tv.telvy.data.thirdparty.api.DislikeSource
import tv.telvy.data.thirdparty.api.SponsorBlockCategories
import tv.telvy.data.thirdparty.api.SponsorBlockSegments
import tv.telvy.data.thirdparty.api.VideoBrandingData
import tv.telvy.data.thirdparty.api.VideoVotes
import tv.telvy.player.api.SegmentAction
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.update

/** Returns [segments] per video (unknown videos: []) and records lookups and skip reports. */
@OptIn(ExperimentalAtomicApi::class)
public class FakeSponsorBlockSegments(
    private val segments: Map<VideoId, List<Segment>> = emptyMap(),
) : SponsorBlockSegments {
    private val callLog = AtomicReference(emptyList<VideoId>())
    private val reportLog = AtomicReference(emptyList<Pair<VideoId, Segment>>())

    public val calls: List<VideoId> get() = callLog.load()
    public val reported: List<Pair<VideoId, Segment>> get() = reportLog.load()

    override suspend fun segments(videoId: VideoId): List<Segment> {
        callLog.update { it + videoId }
        return segments[videoId].orEmpty()
    }

    override fun reportSkipped(videoId: VideoId, segment: Segment) {
        reportLog.update { it + (videoId to segment) }
    }
}

/** In-memory category actions; [resetToDefaults] restores [SponsorBlockCategories.Defaults]. */
public class FakeSponsorBlockCategories(
    initial: Map<SegmentCategory, SegmentAction> = SponsorBlockCategories.Defaults,
) : SponsorBlockCategories {
    private val state = MutableStateFlow(SponsorBlockCategories.Defaults + initial)

    override val actions: StateFlow<Map<SegmentCategory, SegmentAction>> = state.asStateFlow()

    override suspend fun setAction(category: SegmentCategory, action: SegmentAction) {
        state.value += category to action
    }

    override suspend fun resetToDefaults() {
        state.value = SponsorBlockCategories.Defaults
    }
}

/** Returns [votes] per video (unknown videos: null) and records lookups. */
@OptIn(ExperimentalAtomicApi::class)
public class FakeDislikeSource(public var votes: Map<VideoId, VideoVotes> = emptyMap()) : DislikeSource {
    private val callLog = AtomicReference(emptyList<VideoId>())

    public val calls: List<VideoId> get() = callLog.load()

    override suspend fun votes(videoId: VideoId): VideoVotes? {
        callLog.update { it + videoId }
        return votes[videoId]
    }
}

/**
 * Returns [branding] per video (unknown videos: null). [thumbnailUrl] returns a URL in the real service's format while
 * [thumbnailsEnabled] is true, else null.
 */
public class FakeBrandingSource(
    public var branding: Map<VideoId, VideoBrandingData> = emptyMap(),
    public var thumbnailsEnabled: Boolean = false,
) : BrandingSource {
    override suspend fun branding(videoId: VideoId): VideoBrandingData? = branding[videoId]

    override fun thumbnailUrl(videoId: VideoId, frame: BrandingThumbnail.Frame): String? =
        if (!thumbnailsEnabled) {
            null
        } else {
            "https://dearrow-thumb.ajay.app/api/v1/getThumbnail?videoID=${videoId.value}" +
                "&time=${frame.timestamp.inWholeMilliseconds / MILLIS_PER_SECOND}" +
                "&redirectUrl=https%3A%2F%2Fi.ytimg.com%2Fvi%2F${videoId.value}%2Fhqdefault.jpg"
        }

    private companion object {
        const val MILLIS_PER_SECOND = 1000
    }
}
