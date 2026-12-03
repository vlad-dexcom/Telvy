package tv.telvy.feature.player

import tv.telvy.core.common.AppResult
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.YouTubeSource

/**
 * Playlist context of the player (features-public §3.8, AC-47): pages `playlist`/`playlistItems` until it finds the
 * current video, then returns the item after it, loading one more page when the current video ends a page. Mixes
 * (`RD…`) work the same way. Paging stops after [MaxPages] pages, so a huge or endless playlist cannot keep the
 * player busy.
 */
internal class PlaylistCursor(
    private val source: YouTubeSource,
    private val playlistId: PlaylistId,
) {
    private val entries = mutableListOf<VideoId>()

    /** The entries loaded so far by [nextAfter], in playlist order (remote-sender §3.8: sent to a TV, ≤ 200). */
    val loaded: List<VideoId> get() = entries.toList()

    /**
     * The video after [current]; null at the end of the playlist, when [current] is not in it (within [MaxPages]
     * pages) or when a page fails to load: the player then has no "next" (it does not fall back to related).
     */
    suspend fun nextAfter(current: VideoId): Video? {
        var found = false
        entries.clear()
        var page = firstPage()
        var pages = 1
        while (page != null) {
            entries += page.items.map { it.id }
            for (video in page.items) {
                if (found && video.id != current) return video
                if (video.id == current) found = true
            }
            val next = page.next.takeIf { pages < MaxPages }
            page = next?.let { itemsPage(it) }
            pages++
        }
        return null
    }

    private suspend fun firstPage(): Page<Video>? =
        (source.playlist(playlistId) as? AppResult.Success)?.value?.items

    private suspend fun itemsPage(token: PageToken): Page<Video>? =
        (source.playlistItems(playlistId, token) as? AppResult.Success)?.value

    companion object {
        const val MaxPages: Int = 20
    }
}
