package tv.telvy.data.youtube.newpipe

import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.data.youtube.api.ChannelTab
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.TrendingCategory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Channels (AC-15), playlists (AC-16) and trending kiosks (AC-17). */
class BrowseFixtureTest : LogCheckingTest() {
    private val lofiGirl = ChannelId("UCSJ4gkVC6NrvII8umztf0Ow")

    @Test
    fun ac15ChannelMapsDetailsAndTabs() = runTest {
        val fixture = FixtureSupport.source("channel")
        val details = fixture.source.channel(lofiGirl).success()
        assertEquals(lofiGirl, details.channel.id)
        assertEquals("Lofi Girl", details.channel.name)
        assertEquals("@LofiGirl", details.handle)
        assertTrue(details.channel.avatar.isNotEmpty() && details.banners.isNotEmpty())
        assertTrue(assertNotNull(details.channel.subscriberCount) > 1_000_000)
        assertTrue(details.isVerified)
        assertTrue(details.description.isNotBlank())
        assertEquals(ChannelTab.entries, details.tabs)
    }

    @Test
    fun ac15ChannelTabsReturnItemsAndFollowNext() = runTest {
        val fixture = FixtureSupport.source("channel-tabs")
        val videos = fixture.source.channelTab(lofiGirl, ChannelTab.Videos).success()
        assertTrue(videos.items.isNotEmpty() && videos.items.all { it is ContentItem.VideoItem })
        val second = fixture.source.channelTab(lofiGirl, ChannelTab.Videos, assertNotNull(videos.next)).success()
        assertTrue(second.items.isNotEmpty())
        val firstIds = videos.items.map { (it as ContentItem.VideoItem).video.id }.toSet()
        assertTrue(second.items.any { (it as ContentItem.VideoItem).video.id !in firstIds })
        val shorts = fixture.source.channelTab(lofiGirl, ChannelTab.Shorts).success()
        assertTrue(shorts.items.isNotEmpty())
        val live = fixture.source.channelTab(lofiGirl, ChannelTab.Live).success()
        assertTrue(live.items.filterIsInstance<ContentItem.VideoItem>().any { it.video.isLive })
        val playlists = fixture.source.channelTab(lofiGirl, ChannelTab.Playlists).success()
        assertTrue(playlists.items.isNotEmpty() && playlists.items.all { it is ContentItem.PlaylistItem })
    }

    @Test
    fun ac15MissingTabIsUnsupported() = runTest {
        val fixture = FixtureSupport.source("channel-missing-tab")
        val error = fixture.source.channelTab(ChannelId("UCsXVk37bltHxD1rDPwtNM8Q"), ChannelTab.Live).failure()
        assertEquals(UnavailableReason.Unsupported, (error as AppError.Unavailable).reason)
    }

    @Test
    fun ac16PlaylistPagesChainUntilNull() = runTest {
        val id = PlaylistId("PLtgfAG7SN7m_89NLQQ40pwQnQdIO9Ev7C")
        val fixture = FixtureSupport.source("playlist")
        val page = fixture.source.playlist(id).success()
        assertEquals(id, page.playlist.id)
        assertTrue(page.playlist.title.isNotBlank())
        assertTrue(page.playlist.thumbnails.isNotEmpty())
        val total = assertNotNull(page.playlist.videoCount)
        val videos = page.items.items.toMutableList()
        var next = page.items.next
        while (next != null) {
            val more = fixture.source.playlistItems(id, next).success()
            videos += more.items
            next = more.next
        }
        assertTrue(videos.size > 100, "only ${videos.size} of $total")
        assertTrue(videos.size <= total)
    }

    @Test
    fun ac16MixPlaylistWorks() = runTest {
        val id = PlaylistId("RDdQw4w9WgXcQ")
        val fixture = FixtureSupport.source("playlist-mix")
        val page = fixture.source.playlist(id).success()
        assertTrue(page.items.items.isNotEmpty())
        val more = fixture.source.playlistItems(id, assertNotNull(page.items.next)).success()
        assertTrue(more.items.isNotEmpty())
    }

    @Test
    fun ac17TrendingRequestsTheMatchingKiosks() = runTest {
        val fixture = FixtureSupport.source("trending")
        val results = TrendingCategory.entries.associateWith { fixture.source.trending(it) }
        // Live and Gaming return videos. With NewPipeExtractor v0.27.1 YouTube currently returns no items for the
        // Music and Movies charts and NewPipe fails to parse Podcasts (upstream); those must still be a Success with
        // valid (possibly no) videos or a Parsing failure, never an exception.
        listOf(TrendingCategory.Live, TrendingCategory.Gaming).forEach { category ->
            val page = results.getValue(category).success()
            assertTrue(page.items.isNotEmpty(), "$category returned no videos")
        }
        assertTrue(results.getValue(TrendingCategory.Live).success().items.any { it.isLive })
        listOf(TrendingCategory.Music, TrendingCategory.MoviesAndTrailers, TrendingCategory.Podcasts).forEach {
            val result = results.getValue(it)
            if (result is AppResult.Failure) assertIs<AppError.Parsing>(result.error, "$it")
        }
        val browse = fixture.requests.all.filter { "/youtubei/v1/browse" in it.url || "charts" in it.url }
        assertTrue(browse.size >= TrendingCategory.entries.size, "one kiosk request per category")
        assertNull(fixture.unexpectedRequests.firstOrNull())
    }
}
