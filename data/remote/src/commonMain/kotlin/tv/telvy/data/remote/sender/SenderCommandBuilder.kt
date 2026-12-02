package tv.telvy.data.remote.sender

import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.data.remote.OutgoingMessage
import tv.telvy.data.remote.Validation
import tv.telvy.data.remote.api.sender.SenderQueue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The outgoing allow-list (remote-sender §3.5): one function per allowed Lounge command, each re-validated with the
 * receiver's rules (remote-control V2–V6). There is no way to send a command by name. Pure.
 */
@Suppress("TooManyFunctions")
internal object SenderCommandBuilder {
    const val MAX_QUEUE: Int = 200
    private val MAX_TIME = Validation.MAX_TIME_SECONDS.seconds
    private const val MAX_VOLUME = 100
    private const val MS_PER_SECOND = 1000
    private const val MS_DIGITS = 3

    /** `setPlaylist`; null if the queue or [start] fails V2–V5. */
    fun setPlaylist(queue: SenderQueue, start: Duration): OutgoingMessage? {
        if (!valid(queue) || start.isNegative() || start > MAX_TIME) return null
        return OutgoingMessage(
            "setPlaylist",
            buildMap {
                put("videoId", queue.videoIds[queue.currentIndex].value)
                put("videoIds", queue.videoIds.joinToString(",") { it.value })
                put("currentIndex", queue.currentIndex.toString())
                queue.playlistId?.let { put("listId", it.value) }
                put("currentTime", seconds(start))
            },
        )
    }

    /** `updatePlaylist`; null if the queue fails V2–V4. */
    fun updatePlaylist(queue: SenderQueue): OutgoingMessage? {
        if (!valid(queue)) return null
        return OutgoingMessage(
            "updatePlaylist",
            buildMap {
                put("videoIds", queue.videoIds.joinToString(",") { it.value })
                put("currentIndex", queue.currentIndex.toString())
                queue.playlistId?.let { put("listId", it.value) }
            },
        )
    }

    fun play(): OutgoingMessage = OutgoingMessage("play", emptyMap())

    fun pause(): OutgoingMessage = OutgoingMessage("pause", emptyMap())

    fun next(): OutgoingMessage = OutgoingMessage("next", emptyMap())

    fun previous(): OutgoingMessage = OutgoingMessage("previous", emptyMap())

    fun stopVideo(): OutgoingMessage = OutgoingMessage("stopVideo", emptyMap())

    /** `seekTo`, [position] clamped to `0..duration` (or `0..86 400 s` when unknown). */
    fun seekTo(position: Duration, duration: Duration?): OutgoingMessage {
        val max = duration?.takeIf { it.isPositive() && it <= MAX_TIME } ?: MAX_TIME
        return OutgoingMessage("seekTo", mapOf("newTime" to seconds(position.coerceIn(Duration.ZERO, max))))
    }

    /** `setVolume`; null if [volume] is outside V6. */
    fun setVolume(volume: Int, muted: Boolean?): OutgoingMessage? {
        if (volume !in 0..MAX_VOLUME) return null
        return OutgoingMessage(
            "setVolume",
            buildMap {
                put("volume", volume.toString())
                muted?.let { put("muted", it.toString()) }
            },
        )
    }

    fun getNowPlaying(): OutgoingMessage = OutgoingMessage("getNowPlaying", emptyMap())

    fun getVolume(): OutgoingMessage = OutgoingMessage("getVolume", emptyMap())

    /** V2–V4: 1..200 valid IDs, index in range, a valid playlist ID when present. */
    fun valid(queue: SenderQueue): Boolean =
        queue.videoIds.size in 1..MAX_QUEUE &&
            queue.currentIndex in queue.videoIds.indices &&
            queue.videoIds.all { VideoId.parseOrNull(it.value) != null } &&
            queue.playlistId.let { it == null || PlaylistId.parseOrNull(it.value) != null }

    /** Decimal seconds with millisecond precision (three decimals), e.g. `12.345`. */
    fun seconds(duration: Duration): String {
        val ms = duration.inWholeMilliseconds.coerceAtLeast(0)
        return "${ms / MS_PER_SECOND}.${(ms % MS_PER_SECOND).toString().padStart(MS_DIGITS, '0')}"
    }
}
