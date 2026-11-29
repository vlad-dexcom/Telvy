package tv.telvy.feature.channel

import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.youtube.api.ChannelDetails
import tv.telvy.data.youtube.api.ChannelTab
import tv.telvy.data.youtube.api.ContentItem

internal object ChannelFixtures {
    fun details(tabs: List<ChannelTab> = listOf(ChannelTab.Videos, ChannelTab.Shorts, ChannelTab.Playlists)) =
        ChannelDetails(
            channel = Fixtures.channel,
            handle = "@sample",
            description = "About the sample channel",
            banners = emptyList(),
            isVerified = true,
            tabs = tabs,
        )

    fun videoId(n: Int): VideoId = VideoId("v" + n.toString().padStart(10, '0'))

    fun videos(range: IntRange): List<ContentItem> =
        range.map { ContentItem.VideoItem(Fixtures.video.copy(id = videoId(it), title = "Video $it")) }

    val playlistItem: ContentItem =
        ContentItem.PlaylistItem(Fixtures.playlist.copy(id = PlaylistId("PLsample"), title = "Sample list"))
}
