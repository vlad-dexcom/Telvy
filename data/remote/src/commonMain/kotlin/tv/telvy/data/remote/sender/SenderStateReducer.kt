package tv.telvy.data.remote.sender

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import tv.telvy.core.model.VideoId
import tv.telvy.data.remote.LoungeMessage
import tv.telvy.data.remote.Validation
import tv.telvy.data.remote.api.sender.TvPlayState
import tv.telvy.data.remote.api.sender.TvPlayback
import kotlin.time.Duration
import kotlin.time.Instant

/** What one incoming message changes (remote-sender §3.5). Everything is display-only. */
internal sealed interface SenderInbound {
    /** New [playback]. [isState] = a `nowPlaying`/`onStateChange` (the approval signal, §3.3). */
    class Playback(val playback: TvPlayback, val isState: Boolean) : SenderInbound

    /** `loungeStatus` (is a `LOUNGE_SCREEN` member present) or `loungeScreenDisconnected`. */
    class ScreenPresence(val online: Boolean) : SenderInbound

    /** Unknown, irrelevant (`remoteConnected`, relayed commands, …) or invalid: counted, logged by name only. */
    class Ignored(val name: String) : SenderInbound
}

/**
 * Maps incoming Lounge messages to [SenderInbound] (§3.5). Pure. Only the listed fields are read; `loungeStatus` yields
 * only whether the screen is present (no member ID or name leaves this function); values outside V5/V6 are ignored.
 */
@Suppress("ReturnCount", "TooManyFunctions")
internal object SenderStateReducer {
    private val json = Json { ignoreUnknownKeys = true }
    private const val SCREEN_TYPE = "LOUNGE_SCREEN"

    fun reduce(message: LoungeMessage, current: TvPlayback?, now: Instant): SenderInbound {
        val args = message.payload.firstOrNull() as? JsonObject
        return when (message.name) {
            "nowPlaying" -> nowPlaying(args, current, now)
            "onStateChange" -> stateChange(message.name, args, current, now)
            "onVolumeChanged" -> volume(message.name, args, current, now)
            "onHasPreviousNextChanged" -> previousNext(message.name, args, current, now)
            "loungeStatus" -> loungeStatus(message.name, args)
            "loungeScreenDisconnected" -> SenderInbound.ScreenPresence(false)
            else -> SenderInbound.Ignored(message.name)
        }
    }

    private fun nowPlaying(args: JsonObject?, current: TvPlayback?, now: Instant): SenderInbound {
        val videoId = args?.string("videoId")?.let(VideoId::parseOrNull)
        val sameVideo = videoId != null && videoId == current?.videoId
        val position = Validation.time(args?.string("currentTime"))
            ?: if (sameVideo) current.position else Duration.ZERO
        val playback = TvPlayback(
            videoId = videoId,
            state = state(args?.string("state"), videoId)
                ?: if (videoId == null) TvPlayState.Idle else TvPlayState.Unstarted,
            position = if (videoId == null) Duration.ZERO else position,
            positionAt = now,
            duration = reportedDuration(args, current?.duration?.takeIf { sameVideo }),
            volume = current?.volume,
            muted = current?.muted,
            hasPrevious = current?.hasPrevious ?: false,
            hasNext = current?.hasNext ?: false,
        )
        return SenderInbound.Playback(playback, isState = true)
    }

    private fun stateChange(name: String, args: JsonObject?, current: TvPlayback?, now: Instant): SenderInbound {
        if (args == null) return SenderInbound.Ignored(name)
        val base = current ?: empty(now)
        val position = Validation.time(args.string("currentTime"))
        val playback = base.copy(
            state = state(args.string("state"), base.videoId) ?: base.state,
            position = position ?: base.position,
            positionAt = if (position != null) now else base.positionAt,
            duration = reportedDuration(args, base.duration),
        )
        return SenderInbound.Playback(playback, isState = true)
    }

    private fun volume(name: String, args: JsonObject?, current: TvPlayback?, now: Instant): SenderInbound {
        val volume = Validation.volume(args?.string("volume")) ?: return SenderInbound.Ignored(name)
        val muted = when (Validation.muted(args?.string("muted"))) {
            Validation.Tristate.True -> true
            Validation.Tristate.False -> false
            Validation.Tristate.Absent -> current?.muted
            Validation.Tristate.Invalid -> return SenderInbound.Ignored(name)
        }
        return SenderInbound.Playback((current ?: empty(now)).copy(volume = volume, muted = muted), isState = false)
    }

    private fun previousNext(name: String, args: JsonObject?, current: TvPlayback?, now: Instant): SenderInbound {
        val previous = bool(args?.string("hasPrevious"))
        val next = bool(args?.string("hasNext"))
        if (previous == null && next == null) return SenderInbound.Ignored(name)
        val base = current ?: empty(now)
        val playback = base.copy(hasPrevious = previous ?: base.hasPrevious, hasNext = next ?: base.hasNext)
        return SenderInbound.Playback(playback, isState = false)
    }

    private fun loungeStatus(name: String, args: JsonObject?): SenderInbound {
        val text = args?.string("devices") ?: return SenderInbound.Ignored(name)
        val devices = try {
            json.parseToJsonElement(text) as? JsonArray
        } catch (_: SerializationException) {
            null
        } ?: return SenderInbound.Ignored(name)
        val screen = devices.any { (it as? JsonObject)?.string("type") == SCREEN_TYPE }
        return SenderInbound.ScreenPresence(screen)
    }

    private fun empty(now: Instant) = TvPlayback(
        videoId = null,
        state = TvPlayState.Idle,
        position = Duration.ZERO,
        positionAt = now,
        duration = null,
        volume = null,
        muted = null,
        hasPrevious = false,
        hasNext = false,
    )

    /** remote-control §3.3 state codes; an unknown code is `Unstarted`; `0` without a video is `Idle`. */
    private fun state(code: String?, videoId: VideoId?): TvPlayState? = when (code) {
        null -> null
        "1" -> TvPlayState.Playing
        "2" -> TvPlayState.Paused
        "3" -> TvPlayState.Buffering
        "0" -> if (videoId == null) TvPlayState.Idle else TvPlayState.Ended
        else -> TvPlayState.Unstarted
    }

    /** V5; a reported `0` means not known (idle or live); an absent or invalid value keeps [previous]. */
    private fun reportedDuration(args: JsonObject?, previous: Duration?): Duration? {
        val reported = Validation.time(args?.string("duration")) ?: return previous
        return reported.takeIf { it.isPositive() }
    }

    private fun bool(value: String?): Boolean? = when (value) {
        "true" -> true
        "false" -> false
        else -> null
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
