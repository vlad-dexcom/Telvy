package tv.telvy.data.thirdparty.api

import tv.telvy.core.model.VideoId
import kotlin.time.Duration

public sealed interface BrandingThumbnail {
    /** The community picked the original YouTube thumbnail: show it unchanged. */
    public data object Original : BrandingThumbnail

    /** A frame at [timestamp] of the video, rendered by the DeArrow thumbnail service (spec §3.5.2). */
    public data class Frame(val timestamp: Duration) : BrandingThumbnail
}

/** Trusted community branding for one video; a null field means "keep the YouTube value". */
public data class VideoBrandingData(val videoId: VideoId, val title: String?, val thumbnail: BrandingThumbnail?)

public interface BrandingSource {
    /** null when DeArrow is disabled, the video has no trusted branding, or the request fails. Never throws. */
    public suspend fun branding(videoId: VideoId): VideoBrandingData?

    /** https URL of the rendered frame, or null when thumbnails are disabled (DeArrowThumbnailsEnabled = false). */
    public fun thumbnailUrl(videoId: VideoId, frame: BrandingThumbnail.Frame): String?

    public companion object {
        public val None: BrandingSource = object : BrandingSource {
            override suspend fun branding(videoId: VideoId): VideoBrandingData? = null

            override fun thumbnailUrl(videoId: VideoId, frame: BrandingThumbnail.Frame): String? = null
        }
    }
}
