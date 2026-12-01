package tv.telvy.feature.playlist

import tv.telvy.core.model.VideoId

/** Test tags of the playlist screen. */
internal object PlaylistTags {
    const val Loading: String = "playlist:loading"
    const val Header: String = "playlist:header"
    const val HeaderPlaceholder: String = "playlist:header-placeholder"
    const val PlayAll: String = "playlist:play-all"
    const val PlayAllIcon: String = "playlist:play-all-icon"
    const val Owner: String = "playlist:owner"
    const val Items: String = "playlist:items"

    fun item(id: VideoId): String = "playlist:item:${id.value}"

    fun position(id: VideoId): String = "playlist:position:${id.value}"

    fun placeholder(index: Int): String = "playlist:placeholder:$index"
}
