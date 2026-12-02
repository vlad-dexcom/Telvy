package tv.telvy.data.remote.sender

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import tv.telvy.core.security.SecureStorage
import tv.telvy.core.security.getString
import tv.telvy.core.security.putString
import tv.telvy.data.remote.LoungeToken
import tv.telvy.data.remote.Validation
import tv.telvy.data.remote.api.sender.RemoteSender
import tv.telvy.data.remote.api.sender.SavedScreen
import tv.telvy.data.remote.api.sender.SavedScreenId
import tv.telvy.data.remote.api.sender.ScreenKind
import tv.telvy.data.remote.sanitizeDeviceName
import kotlin.time.Instant

/** One remembered TV (§3.6). The screen ID, token and device ID are bearer-like secrets: never logged. */
@Serializable
internal data class StoredScreen(
    val localId: String,
    val screenId: String,
    val name: String,
    val kind: ScreenKind,
    val deviceId: String,
    val loungeToken: String,
    val expiration: Long,
    val lastUsed: Long,
) {
    val token: LoungeToken get() = LoungeToken(loungeToken, Instant.fromEpochMilliseconds(expiration))

    fun toSaved(): SavedScreen =
        SavedScreen(SavedScreenId(localId), name, kind, Instant.fromEpochMilliseconds(lastUsed))

    fun valid(): Boolean = LocalId.matches(localId) && Validation.isScreenId(screenId) &&
        Validation.isLoungeToken(loungeToken) && Validation.isDeviceId(deviceId)

    override fun toString(): String = "StoredScreen(kind=$kind)"

    companion object {
        val LocalId: Regex = Regex("[A-Za-z0-9_-]{22}")
    }
}

/**
 * The sender's only persistent state: one [SecureStorage] value [KEY] (JSON, ≤ [MAX_BYTES], at most
 * [RemoteSender.MAX_SAVED_SCREENS] TVs, most recently used first, oldest dropped). Storage exceptions propagate.
 */
internal class SenderStore(private val storage: SecureStorage) {
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(StoredScreen.serializer())

    suspend fun isAvailable(): Boolean = try {
        storage.isAvailable()
    } catch (@Suppress("TooGenericExceptionCaught") _: Exception) {
        false
    }

    /** Valid entries only (anything malformed is dropped), most recent first. */
    @Suppress("ReturnCount")
    suspend fun load(): List<StoredScreen> {
        val text = storage.getString(KEY) ?: return emptyList()
        if (text.length > MAX_BYTES) return emptyList()
        val list = try {
            json.decodeFromString(serializer, text)
        } catch (_: SerializationException) {
            return emptyList()
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }
        return list.filter { it.valid() }
            .map { it.copy(name = sanitizeDeviceName(it.name)) }
            .distinctBy { it.localId }
            .sortedByDescending { it.lastUsed }
            .take(RemoteSender.MAX_SAVED_SCREENS)
    }

    /** Writes [screens] (sorted, capped by count and size); returns what was written. */
    suspend fun save(screens: List<StoredScreen>): List<StoredScreen> {
        var kept = screens.sortedByDescending { it.lastUsed }.take(RemoteSender.MAX_SAVED_SCREENS)
        var text = json.encodeToString(serializer, kept)
        while (text.encodeToByteArray().size > MAX_BYTES && kept.isNotEmpty()) {
            kept = kept.dropLast(1)
            text = json.encodeToString(serializer, kept)
        }
        if (kept.isEmpty()) storage.remove(KEY) else storage.putString(KEY, text)
        return kept
    }

    companion object {
        const val KEY: String = "remote.sender.screens"
        const val MAX_BYTES: Int = 8 * 1024
    }
}
