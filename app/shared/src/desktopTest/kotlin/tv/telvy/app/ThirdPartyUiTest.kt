@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.app

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.core.model.Segment
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.VideoId
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.ui.VideoBranding
import tv.telvy.data.thirdparty.api.BrandingSource
import tv.telvy.data.thirdparty.api.BrandingThumbnail
import tv.telvy.data.thirdparty.api.VideoBrandingData
import tv.telvy.data.thirdparty.testing.FakeBrandingSource
import tv.telvy.data.thirdparty.testing.FakeSponsorBlockCategories
import tv.telvy.data.thirdparty.testing.FakeSponsorBlockSegments
import tv.telvy.player.api.SegmentAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** third-party §3.6 adapters in `:app:shared` (AC-24, AC-27, AC-28). */
class ThirdPartyUiTest {
    private val videoId = VideoId("dQw4w9WgXcQ")

    /** AC-24: actions are the stored category actions while enabled, all Off while disabled, and follow toggles. */
    @Test
    fun ac24ActionsFollowTheSponsorBlockToggle() = runTest {
        val settings = MapSettings()
        val categories = FakeSponsorBlockCategories(mapOf(SegmentCategory.Intro to SegmentAction.Skip))
        val segments = FakeSponsorBlockSegments()
        val source = SponsorBlockSegmentSkipSource(segments, categories, settings, backgroundScope)
        runCurrent()
        assertSame(segments, source.provider)
        assertEquals(categories.actions.value, source.actions.value)

        settings.set(AppSettings.SponsorBlockEnabled, false)
        runCurrent()
        assertEquals(SegmentCategory.entries.associateWith { SegmentAction.Off }, source.actions.value)

        settings.set(AppSettings.SponsorBlockEnabled, true)
        categories.setAction(SegmentCategory.Sponsor, SegmentAction.Ask)
        runCurrent()
        assertEquals(categories.actions.value, source.actions.value)
        assertEquals(SegmentAction.Ask, source.actions.value[SegmentCategory.Sponsor])
    }

    /** AC-24: onSkipped reaches SponsorBlockSegments.reportSkipped exactly once. */
    @Test
    fun ac24OnSkippedReportsOnce() = runTest {
        val segments = FakeSponsorBlockSegments()
        val categories = FakeSponsorBlockCategories()
        val source = SponsorBlockSegmentSkipSource(segments, categories, MapSettings(), backgroundScope)
        val segment = Segment(10.seconds, 20.seconds, SegmentCategory.Sponsor)
        source.onSkipped(videoId, segment)
        assertEquals(listOf(videoId to segment), segments.reported)
    }

    /** AC-27: while DeArrow is disabled the adapter returns null without calling the source. */
    @Test
    fun ac27BrandingIsNullWithoutCallingTheSourceWhileDisabled() = runTest {
        var calls = 0
        val source = object : BrandingSource {
            override suspend fun branding(videoId: VideoId): VideoBrandingData? {
                calls++
                return VideoBrandingData(videoId, "Title", null)
            }

            override fun thumbnailUrl(videoId: VideoId, frame: BrandingThumbnail.Frame): String? {
                calls++
                return null
            }
        }
        assertNull(DeArrowVideoBrandingProvider(source, MapSettings()).branding(videoId))
        assertEquals(0, calls)
    }

    /** AC-27: title is passed through; a Frame becomes a 1280×720 thumbnail, Original or no URL gives none. */
    @Test
    fun ac27BrandingMapsTitleAndFrame() = runTest {
        val settings = MapSettings().apply { set(AppSettings.DeArrowEnabled, true) }
        val frame = VideoBrandingData(videoId, "Better title", BrandingThumbnail.Frame(42.seconds))
        val source = FakeBrandingSource(mapOf(videoId to frame), thumbnailsEnabled = true)
        val provider = DeArrowVideoBrandingProvider(source, settings)
        val url = checkNotNull(source.thumbnailUrl(videoId, BrandingThumbnail.Frame(42.seconds)))
        assertEquals(VideoBranding("Better title", Thumbnail(url, 1280, 720)), provider.branding(videoId))

        source.thumbnailsEnabled = false
        assertEquals(VideoBranding("Better title", null), provider.branding(videoId))

        source.branding = mapOf(videoId to VideoBrandingData(videoId, "T", BrandingThumbnail.Original))
        source.thumbnailsEnabled = true
        assertEquals(VideoBranding("T", null), provider.branding(videoId))

        source.branding = mapOf(videoId to VideoBrandingData(videoId, null, BrandingThumbnail.Original))
        assertNull(provider.branding(videoId))
    }

    /** AC-28: DeArrow frames pass the app image policy only while DeArrow and its thumbnails are both on. */
    @Test
    fun ac28ImagePolicyFollowsTheThumbnailToggles() = runTest {
        val settings = MapSettings()
        val policy = thirdPartyImagePolicy(settings, backgroundScope)
        val frame = "https://dearrow-thumb.ajay.app/api/v1/getThumbnail?videoID=${videoId.value}&time=42"
        val youtube = "https://i.ytimg.com/vi/${videoId.value}/hqdefault.jpg"
        runCurrent()
        assertTrue(policy.isAllowed(youtube))
        assertFalse(policy.isAllowed(frame))

        settings.set(AppSettings.DeArrowThumbnailsEnabled, true)
        runCurrent()
        assertFalse(policy.isAllowed(frame), "thumbnails need DeArrow itself too")

        settings.set(AppSettings.DeArrowEnabled, true)
        runCurrent()
        assertTrue(policy.isAllowed(frame))
        assertFalse(policy.isAllowed("https://dearrow-thumb.ajay.app/api/v1/other"))
        assertFalse(policy.isAllowed("https://sponsor.ajay.app/api/v1/getThumbnail"))

        settings.set(AppSettings.DeArrowThumbnailsEnabled, false)
        runCurrent()
        assertFalse(policy.isAllowed(frame))
        assertTrue(policy.isAllowed(youtube))
    }
}
