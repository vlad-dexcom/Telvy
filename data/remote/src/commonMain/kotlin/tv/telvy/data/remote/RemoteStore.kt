package tv.telvy.data.remote

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import tv.telvy.core.security.SecureStorage
import tv.telvy.core.security.getString
import tv.telvy.core.security.putString
import kotlin.time.Instant

/** The screen's Lounge identity (§7 decision 4). Never logged. */
internal class ScreenIdentity(val screenId: String, val deviceId: String) {
    override fun toString(): String = "ScreenIdentity(***)"
}

internal class LoungeToken(val token: String, val expiration: Instant) {
    override fun toString(): String = "LoungeToken(***)"
}

@Serializable
private class StoredToken(val token: String, val expiration: Long, val screenId: String = "")

/**
 * All remote-control secrets, only in [SecureStorage] (§3.2, AC-5): `remote.screen_id`, `remote.device_id`,
 * `remote.lounge_token`, `remote.approved_devices` (the §3.4 per-identity [PairingState]), `remote.denied_devices`
 * and `remote.dial_udn`. Every value is ≤ [MAX_VALUE_BYTES]. Storage exceptions propagate to the caller.
 */
@Suppress("TooManyFunctions", "ReturnCount")
internal class RemoteStore(private val storage: SecureStorage) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun identity(): ScreenIdentity? {
        val screenId = storage.getString(SCREEN_ID)?.takeIf(Validation::isScreenId) ?: return null
        val deviceId = storage.getString(DEVICE_ID)?.takeIf(Validation::isDeviceId) ?: return null
        return ScreenIdentity(screenId, deviceId)
    }

    suspend fun saveIdentity(identity: ScreenIdentity) {
        storage.putString(SCREEN_ID, identity.screenId)
        storage.putString(DEVICE_ID, identity.deviceId)
    }

    /** The stored token, only if it was issued for [screenId] (a token of a rotated identity is never reused). */
    suspend fun token(screenId: String): LoungeToken? = decode(TOKEN, StoredToken.serializer())
        ?.takeIf { it.screenId == screenId && Validation.isLoungeToken(it.token) }
        ?.let { LoungeToken(it.token, Instant.fromEpochMilliseconds(it.expiration)) }

    suspend fun saveToken(token: LoungeToken, screenId: String) {
        put(TOKEN, json.encodeToString(StoredToken(token.token, token.expiration.toEpochMilliseconds(), screenId)))
    }

    suspend fun pairingState(): PairingState = decode(APPROVED, PairingState.serializer()) ?: PairingState()

    suspend fun savePairingState(state: PairingState) {
        put(APPROVED, json.encodeToString(PairingState.serializer(), state))
    }

    suspend fun denied(): List<String> =
        decode(DENIED, ListSerializer(String.serializer()))?.filter(Validation::isDeviceId).orEmpty()

    suspend fun saveDenied(ids: List<String>) {
        put(DENIED, json.encodeToString(ListSerializer(String.serializer()), ids))
    }

    suspend fun dialUdn(newUdn: () -> String): String {
        storage.getString(DIAL_UDN)?.takeIf { UdnPattern.matches(it) }?.let { return it }
        return newUdn().also { storage.putString(DIAL_UDN, it) }
    }

    /** P8 rotation: the identity, its token and its pairing state go; the denied list and the DIAL UDN stay. */
    suspend fun clearIdentity() {
        listOf(SCREEN_ID, DEVICE_ID, TOKEN, APPROVED).forEach { storage.remove(it) }
    }

    /** P10 / AC-9: everything. */
    suspend fun clearAll() {
        clearIdentity()
        storage.remove(DENIED)
        storage.remove(DIAL_UDN)
    }

    fun fits(state: PairingState): Boolean =
        json.encodeToString(PairingState.serializer(), state).encodeToByteArray().size <= MAX_VALUE_BYTES

    fun fits(denied: List<String>): Boolean =
        json.encodeToString(ListSerializer(String.serializer()), denied).encodeToByteArray().size <= MAX_VALUE_BYTES

    private suspend fun put(key: String, value: String) {
        check(value.encodeToByteArray().size <= MAX_VALUE_BYTES) { "Value too large" }
        storage.putString(key, value)
    }

    private suspend fun <T> decode(key: String, serializer: kotlinx.serialization.KSerializer<T>): T? {
        val text = storage.getString(key) ?: return null
        if (text.length > MAX_VALUE_BYTES) return null
        return try {
            json.decodeFromString(serializer, text)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    companion object {
        const val SCREEN_ID: String = "remote.screen_id"
        const val DEVICE_ID: String = "remote.device_id"
        const val TOKEN: String = "remote.lounge_token"
        const val APPROVED: String = "remote.approved_devices"
        const val DENIED: String = "remote.denied_devices"
        const val DIAL_UDN: String = "remote.dial_udn"
        const val MAX_VALUE_BYTES: Int = 4096
        private val UdnPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
