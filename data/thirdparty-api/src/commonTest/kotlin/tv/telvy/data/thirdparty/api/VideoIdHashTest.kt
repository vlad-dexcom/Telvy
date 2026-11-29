package tv.telvy.data.thirdparty.api

import kotlinx.coroutines.test.runTest
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.model.VideoId
import tv.telvy.player.api.SegmentAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VideoIdHashTest {
    @Test
    fun ac1PrefixIsTheFirstFourHexCharactersOfSha256() {
        assertEquals("5f6b", VideoIdHash.prefix(VideoId("dQw4w9WgXcQ")))
        assertEquals("6745", VideoIdHash.prefix(VideoId("jNQXAC9IVRw")))
        assertEquals(4, VideoIdHash.PREFIX_LENGTH)
    }

    @Test
    fun ac1PrefixIsAlwaysFourLowerCaseHexCharacters() {
        val alphabet = ('A'..'Z') + ('a'..'z') + ('0'..'9') + '-' + '_'
        repeat(500) { n ->
            val id = VideoId(String(CharArray(11) { alphabet[(n * 31 + it * 17 + n * it) % alphabet.size] }))
            val prefix = VideoIdHash.prefix(id)
            assertTrue(Regex("[0-9a-f]{4}").matches(prefix), prefix)
        }
    }

    @Test
    fun noneImplementationsReturnNoData() = runTest {
        val id = VideoId("dQw4w9WgXcQ")
        assertEquals(emptyList(), SponsorBlockSegments.None.segments(id))
        assertNull(DislikeSource.None.votes(id))
        assertNull(BrandingSource.None.branding(id))
        assertNull(BrandingSource.None.thumbnailUrl(id, BrandingThumbnail.Frame(kotlin.time.Duration.ZERO)))
    }

    @Test
    fun categoryDefaultsCoverEveryCategory() {
        val defaults = SponsorBlockCategories.Defaults
        assertEquals(SegmentCategory.entries.toSet(), defaults.keys)
        assertEquals(SegmentAction.Skip, defaults[SegmentCategory.Sponsor])
        assertEquals(SegmentAction.Off, defaults[SegmentCategory.Filler])
    }
}
