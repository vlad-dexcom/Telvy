package tv.telvy.feature.playlist

import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.PlaylistPage

internal object PlaylistFixtures {
    val playlist: Playlist = Fixtures.playlist.copy(id = PlaylistId("PLsample"), title = "Sample list", videoCount = 6)

    fun videoId(n: Int): VideoId = VideoId("v" + n.toString().padStart(10, '0'))

    fun videos(range: IntRange): List<Video> = range.map { Fixtures.video.copy(id = videoId(it), title = "Video $it") }

    fun page(range: IntRange, next: PageToken?, description: String? = "About"): PlaylistPage =
        PlaylistPage(playlist, description, Page(videos(range), next))
}
