package tv.telvy.core.testing

import tv.telvy.core.model.Account
import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Stable sample domain objects. */
public object Fixtures {
    private val thumbnail = Thumbnail("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", 480, 360)

    public val channel: Channel = Channel(
        id = ChannelId("UCuAXFkgsw1L7xaCfnd5JJOw"),
        name = "Sample Channel",
        avatar = listOf(thumbnail),
        subscriberCount = 1_000_000,
    )

    public val video: Video = Video(
        id = VideoId("dQw4w9WgXcQ"),
        title = "Sample Video",
        channel = ChannelRef(channel.id, channel.name),
        duration = 213.seconds,
        viewCount = 1_500_000_000,
        publishedAt = Instant.fromEpochMilliseconds(1_256_515_200_000),
        thumbnails = listOf(thumbnail),
        isLive = false,
    )

    public val playlist: Playlist = Playlist(
        id = PlaylistId("PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG"),
        title = "Sample Playlist",
        owner = ChannelRef(channel.id, channel.name),
        videoCount = 42,
    )

    public val account: Account = Account(
        id = "account-1",
        displayName = "Sample User",
        email = "user@example.com",
        avatar = listOf(thumbnail),
    )
}
