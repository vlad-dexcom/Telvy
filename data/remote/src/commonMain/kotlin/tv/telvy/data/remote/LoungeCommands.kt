package tv.telvy.data.remote

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.serializer
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.data.remote.api.RemoteCommand
import tv.telvy.data.remote.api.RemoteDeviceKind
import tv.telvy.data.remote.api.RemoteQueue
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.time.Duration

/** A device as reported by `remoteConnected` / `loungeStatus`, after V8/V9. [id] is null when it fails V8. */
internal class LoungeDevice(val id: String?, val rawKey: String, val name: String, val kind: RemoteDeviceKind) {
    override fun toString(): String = "LoungeDevice(kind=$kind)"
}

/** Result of mapping one incoming message through the §3.3 allow-list. */
internal sealed interface Inbound {
    data class Command(val command: RemoteCommand) : Inbound

    data object QueryNowPlaying : Inbound

    data object QueryVolume : Inbound

    class Joined(val device: LoungeDevice) : Inbound

    class Left(val rawKey: String) : Inbound

    class Status(val devices: List<LoungeDevice>) : Inbound

    class SessionId(val sid: String) : Inbound

    class GSessionId(val gsessionid: String) : Inbound

    data object Noop : Inbound

    /** Not on the allow-list: counted in `ignoredCommands`, logged by name only. */
    class Ignored(val name: String) : Inbound

    /** On the allow-list but failed validation: nothing is emitted. */
    class Rejected(val name: String) : Inbound
}

// Per-command argument classes: only the listed fields are ever read (ctt, params, playerParams, … are dropped
// unread).
@Serializable
internal class PlaylistArgs(
    val videoId: String? = null,
    val videoIds: String? = null,
    val currentIndex: String? = null,
    val listId: String? = null,
    val currentTime: String? = null,
)

@Serializable
internal class SeekArgs(val newTime: String? = null)

@Serializable
internal class VolumeArgs(val volume: String? = null, val muted: String? = null)

@Serializable
internal class DeviceArgs(
    val id: String? = null,
    val name: String? = null,
    val type: String? = null,
    val app: String? = null,
    val deviceInfo: String? = null,
)

@Serializable
internal class LoungeStatusArgs(val devices: String? = null)

@Serializable
internal class DeviceInfo(val deviceType: String? = null, val clientName: String? = null)

/** §3.3 command allow-list and validation (V2–V6, V8–V9). Pure. */
@OptIn(ExperimentalAtomicApi::class)
@Suppress("TooManyFunctions", "ReturnCount")
internal object LoungeCommands {
    private val invalidKeys = AtomicLong(0)

    const val MAX_TRACKED_DEVICES: Int = 16
    private const val MAX_DEVICE_LIST = 64
    private const val MAX_INDEX_DIGITS = 3
    const val IMPOSTOR_KEY: String = "!own-device-id"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
        coerceInputValues = false
    }

    private val simple: Map<String, RemoteCommand> = mapOf(
        "play" to RemoteCommand.Play,
        "pause" to RemoteCommand.Pause,
        "next" to RemoteCommand.Next,
        "previous" to RemoteCommand.Previous,
        "stopVideo" to RemoteCommand.Stop,
    )

    /**
     * [ownDeviceId] is this screen's lounge `device_id`: only that entry is not a remote. The `type` field is the
     * `device=` value a sender chooses when it binds, so it is never trusted (a sender binding as `LOUNGE_SCREEN` is
     * tracked like any other member).
     */
    @Suppress("CyclomaticComplexMethod")
    fun map(message: LoungeMessage, currentQueue: RemoteQueue?, ownDeviceId: String? = null): Inbound {
        val name = message.name
        val args = message.payload.firstOrNull()
        simple[name]?.let { return Inbound.Command(it) }
        return when (name) {
            "setPlaylist", "setVideo" -> playQueue(name, args)
            "updatePlaylist" -> updateQueue(name, args, currentQueue)
            "seekTo" -> decode<SeekArgs>(args)?.let { a ->
                Validation.time(a.newTime)?.let { Inbound.Command(RemoteCommand.SeekTo(it)) }
            } ?: Inbound.Rejected(name)
            "setVolume" -> setVolume(name, args)
            "getNowPlaying" -> Inbound.QueryNowPlaying
            "getVolume" -> Inbound.QueryVolume
            "remoteConnected" -> decode<DeviceArgs>(args)?.let { a ->
                Inbound.Joined(if (ownDeviceId != null && a.id == ownDeviceId) impostor(a) else device(a))
            } ?: Inbound.Rejected(name)
            "remoteDisconnected" -> decode<DeviceArgs>(args)?.let { a ->
                Inbound.Left(if (ownDeviceId != null && a.id == ownDeviceId) IMPOSTOR_KEY else rawKey(a.id))
            }
                ?: Inbound.Rejected(name)
            "loungeStatus" -> loungeStatus(name, args, ownDeviceId)
            "c" -> stringAt(message.payload, 0)?.let { Inbound.SessionId(it) } ?: Inbound.Rejected(name)
            "S" -> stringAt(message.payload, 0)?.let { Inbound.GSessionId(it) } ?: Inbound.Rejected(name)
            "noop" -> Inbound.Noop
            else -> Inbound.Ignored(name)
        }
    }

    private fun playQueue(name: String, args: JsonElement?): Inbound {
        val a = decode<PlaylistArgs>(args) ?: return Inbound.Rejected(name)
        val queue = queue(a) ?: return Inbound.Rejected(name)
        val start = if (a.currentTime == null) Duration.ZERO else Validation.time(a.currentTime)
        return start?.let { Inbound.Command(RemoteCommand.PlayQueue(queue, it)) } ?: Inbound.Rejected(name)
    }

    private fun updateQueue(name: String, args: JsonElement?, current: RemoteQueue?): Inbound {
        val a = decode<PlaylistArgs>(args) ?: return Inbound.Rejected(name)
        val queue = queue(a) ?: return Inbound.Rejected(name)
        // Keep the current video playing: position the new queue on it when it is part of the new list.
        val positioned = current?.let { queue.moveTo(it.current) } ?: queue
        return Inbound.Command(RemoteCommand.UpdateQueue(positioned))
    }

    /** V2–V4. */
    private fun queue(a: PlaylistArgs): RemoteQueue? {
        val rawIds = a.videoIds?.split(',') ?: listOfNotNull(a.videoId)
        if (rawIds.isEmpty() || rawIds.size > RemoteQueue.MAX_SIZE) return null
        val ids = rawIds.map { VideoId.parseOrNull(it.trim()) ?: return null }
        val single = a.videoId?.let { VideoId.parseOrNull(it) ?: return null }
        val index = when {
            a.currentIndex != null -> parseIndex(a.currentIndex) ?: return null
            single != null -> ids.indexOf(single).coerceAtLeast(0)
            else -> 0
        }
        val playlistId = a.listId?.let { PlaylistId.parseOrNull(it) }
        return RemoteQueue.of(ids, index, playlistId)
    }

    private fun parseIndex(value: String): Int? =
        value.takeIf { s -> s.length <= MAX_INDEX_DIGITS && s.all { it in '0'..'9' } }?.toIntOrNull()

    private fun setVolume(name: String, args: JsonElement?): Inbound {
        val a = decode<VolumeArgs>(args) ?: return Inbound.Rejected(name)
        val volume = Validation.volume(a.volume) ?: return Inbound.Rejected(name)
        val muted = when (Validation.muted(a.muted)) {
            Validation.Tristate.Absent -> null
            Validation.Tristate.True -> true
            Validation.Tristate.False -> false
            Validation.Tristate.Invalid -> return Inbound.Rejected(name)
        }
        return Inbound.Command(RemoteCommand.SetVolume(volume, muted))
    }

    /**
     * The authoritative member list (P1). Fails closed: a missing, unparsable or oversized `devices` list, or any entry
     * that does not decode, rejects the whole status, so current members (and their blocking) are kept.
     */
    private fun loungeStatus(name: String, args: JsonElement?, ownDeviceId: String?): Inbound {
        val list = decode<LoungeStatusArgs>(args)?.devices?.let { text ->
            try {
                json.parseToJsonElement(text) as? JsonArray
            } catch (_: SerializationException) {
                null
            }
        }
        if (list == null || list.size > MAX_DEVICE_LIST) return Inbound.Rejected(name)
        val entries = list.map { decode<DeviceArgs>(it) ?: return Inbound.Rejected(name) }
        // Exactly one entry is this screen; every further entry with our own ID is an impostor that blocks (P1).
        val ownIndex = if (ownDeviceId == null) -1 else entries.indexOfFirst { it.id == ownDeviceId }
        return Inbound.Status(
            entries.filterIndexed { i, _ -> i != ownIndex }
                .map { if (ownDeviceId != null && it.id == ownDeviceId) impostor(it) else device(it) },
        )
    }

    /**
     * A remote claiming this screen's own `device_id` (visible to lounge members in `loungeStatus`): it is tracked under
     * a fixed key, without a usable ID, so it can never be approved and blocks commands while present (P1, P6).
     */
    private fun impostor(args: DeviceArgs): LoungeDevice =
        LoungeDevice(null, IMPOSTOR_KEY, sanitizeDeviceName(args.name.orEmpty()), RemoteDeviceKind.Unknown)

    fun device(args: DeviceArgs): LoungeDevice {
        val id = args.id?.takeIf(Validation::isDeviceId)
        val info = args.deviceInfo?.let { decode<DeviceInfo>(runCatchingJson(it)) }
        return LoungeDevice(
            id = id,
            rawKey = rawKey(args.id),
            name = sanitizeDeviceName(args.name.orEmpty()),
            kind = kind(info?.deviceType, args.app),
        )
    }

    /**
     * Tracking key: the ID itself when valid. A device without a valid ID (V8) gets a unique key per join that no
     * `remoteDisconnected` can match, so it keeps blocking until an authoritative `loungeStatus` drops it.
     */
    fun rawKey(id: String?): String =
        if (id != null && Validation.isDeviceId(id)) id else "?" + invalidKeys.incrementAndFetch()

    private fun kind(deviceType: String?, app: String?): RemoteDeviceKind {
        val hint = "${deviceType.orEmpty()} ${app.orEmpty()}".lowercase()
        return when {
            "tablet" in hint -> RemoteDeviceKind.Tablet
            "phone" in hint || "android" in hint || "ios" in hint -> RemoteDeviceKind.Phone
            "desktop" in hint || "web" in hint -> RemoteDeviceKind.Desktop
            else -> RemoteDeviceKind.Unknown
        }
    }

    private fun runCatchingJson(text: String): JsonElement? = try {
        json.parseToJsonElement(text)
    } catch (_: SerializationException) {
        null
    }

    private inline fun <reified T> decode(element: JsonElement?): T? {
        val obj = element as? JsonObject ?: return if (element == null) decodeEmpty<T>() else null
        return try {
            json.decodeFromJsonElement<T>(serializer(), obj)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private inline fun <reified T> decodeEmpty(): T? = try {
        json.decodeFromJsonElement<T>(serializer(), JsonObject(emptyMap()))
    } catch (_: SerializationException) {
        null
    }

    private fun stringAt(payload: List<JsonElement>, index: Int): String? =
        (payload.getOrNull(index) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}
