package tv.telvy.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import tv.telvy.core.model.ImageUrlPolicy
import tv.telvy.core.model.Segment
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.VideoId
import tv.telvy.core.model.YouTubeImagePolicy
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.Settings
import tv.telvy.core.ui.DeArrowThumbnailPolicy
import tv.telvy.core.ui.VideoBranding
import tv.telvy.core.ui.VideoBrandingProvider
import tv.telvy.data.thirdparty.api.BrandingSource
import tv.telvy.data.thirdparty.api.BrandingThumbnail
import tv.telvy.data.thirdparty.api.SponsorBlockCategories
import tv.telvy.data.thirdparty.api.SponsorBlockSegments
import tv.telvy.data.thirdparty.api.VideoBrandingData
import tv.telvy.feature.player.SegmentSkipSource
import tv.telvy.player.api.SegmentAction
import tv.telvy.player.api.SegmentProvider

/**
 * third-party §3.6.1: SponsorBlock as the player's segment hook. [actions] are the stored category actions while
 * SponsorBlock is enabled and all Off while it is disabled, so the skipper stops acting on the next position update.
 */
internal class SponsorBlockSegmentSkipSource(
    private val segments: SponsorBlockSegments,
    categories: SponsorBlockCategories,
    settings: Settings,
    scope: CoroutineScope,
) : SegmentSkipSource {
    override val provider: SegmentProvider = segments

    override val actions: StateFlow<Map<SegmentCategory, SegmentAction>> = combine(
        settings.observe(AppSettings.SponsorBlockEnabled),
        categories.actions,
    ) { enabled, actions -> if (enabled) actions else AllOff }
        .stateIn(scope, SharingStarted.Eagerly, AllOff)

    override fun onSkipped(videoId: VideoId, segment: Segment) {
        segments.reportSkipped(videoId, segment)
    }

    private companion object {
        val AllOff: Map<SegmentCategory, SegmentAction> = SegmentCategory.entries.associateWith { SegmentAction.Off }
    }
}

/**
 * third-party §3.6.3: UI branding over DeArrow. Returns null without calling [source] while DeArrow is disabled; a
 * `Frame` becomes a 1280×720 thumbnail when [BrandingSource.thumbnailUrl] gives a URL, `Original` keeps YouTube's.
 */
internal class DeArrowVideoBrandingProvider(
    private val source: BrandingSource,
    private val settings: Settings,
) : VideoBrandingProvider {
    override suspend fun branding(videoId: VideoId): VideoBranding? {
        val data = if (settings.get(AppSettings.DeArrowEnabled)) source.branding(videoId) else null
        return data?.let { toBranding(videoId, it) }
    }

    private fun toBranding(videoId: VideoId, data: VideoBrandingData): VideoBranding? {
        val thumbnail = (data.thumbnail as? BrandingThumbnail.Frame)
            ?.let { source.thumbnailUrl(videoId, it) }
            ?.let { Thumbnail(it, FrameWidth, FrameHeight) }
        return VideoBranding(data.title, thumbnail).takeIf { it.title != null || it.thumbnail != null }
    }

    private companion object {
        const val FrameWidth = 1280
        const val FrameHeight = 720
    }
}

/**
 * Image policy of the app's Coil loader (third-party §3.6.3): YouTube images, plus DeArrow frames only while
 * DeArrowEnabled and DeArrowThumbnailsEnabled are both on (fail-closed until the settings are loaded). The loader
 * checks it on every redirect hop.
 */
internal fun thirdPartyImagePolicy(settings: Settings, scope: CoroutineScope): ImageUrlPolicy {
    val thumbnailsOn = combine(
        settings.observe(AppSettings.DeArrowEnabled),
        settings.observe(AppSettings.DeArrowThumbnailsEnabled),
    ) { enabled, thumbnails -> enabled && thumbnails }
        .stateIn(scope, SharingStarted.Eagerly, false)
    return ImageUrlPolicy { url ->
        YouTubeImagePolicy.isAllowed(url) || (thumbnailsOn.value && DeArrowThumbnailPolicy.isAllowed(url))
    }
}
