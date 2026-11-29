package tv.telvy.core.model

import kotlin.jvm.JvmInline

private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
private val CHANNEL_ID = Regex("UC[A-Za-z0-9_-]{22}")
private val PLAYLIST_ID = Regex("[A-Za-z0-9_-]{2,64}")

/** YouTube video ID: `[A-Za-z0-9_-]{11}`. The constructor throws [IllegalArgumentException] on invalid input. */
@JvmInline
public value class VideoId(public val value: String) {
    init {
        require(VIDEO_ID.matches(value)) { "Invalid video ID" }
    }

    override fun toString(): String = value

    public companion object {
        public fun parseOrNull(value: String): VideoId? = if (VIDEO_ID.matches(value)) VideoId(value) else null
    }
}

/** YouTube channel ID: `UC[A-Za-z0-9_-]{22}`. The constructor throws [IllegalArgumentException] on invalid input. */
@JvmInline
public value class ChannelId(public val value: String) {
    init {
        require(CHANNEL_ID.matches(value)) { "Invalid channel ID" }
    }

    override fun toString(): String = value

    public companion object {
        public fun parseOrNull(value: String): ChannelId? = if (CHANNEL_ID.matches(value)) ChannelId(value) else null
    }
}

/** YouTube playlist ID: `[A-Za-z0-9_-]{2,64}`. The constructor throws [IllegalArgumentException] on invalid input. */
@JvmInline
public value class PlaylistId(public val value: String) {
    init {
        require(PLAYLIST_ID.matches(value)) { "Invalid playlist ID" }
    }

    override fun toString(): String = value

    public companion object {
        public fun parseOrNull(value: String): PlaylistId? =
            if (PLAYLIST_ID.matches(value)) PlaylistId(value) else null
    }
}
