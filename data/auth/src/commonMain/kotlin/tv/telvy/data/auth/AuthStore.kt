package tv.telvy.data.auth

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import tv.telvy.core.common.Redactor
import tv.telvy.core.security.Secret
import tv.telvy.core.security.SecureStorage
import tv.telvy.core.security.SecureStorageCorruptedException

/** Content of `auth.v1.credential.<id>`; `toString()` never shows a token (AC-33). */
internal class StoredCredential(
    val refreshToken: Secret,
    val accessToken: Secret?,
    val accessExpiresAtMs: Long,
    val scope: String?,
) {
    override fun toString(): String =
        "StoredCredential(refreshToken=${Redactor.MASK}, accessToken=${accessToken?.let { Redactor.MASK }}, " +
            "accessExpiresAtMs=$accessExpiresAtMs, scope=$scope)"
}

/** Content of `auth.v1.profile.<id>`. */
internal data class StoredProfile(
    val externalId: String,
    val displayName: String,
    val email: String?,
    val avatarUrl: String?,
)

/** Content of `auth.v1.index`: account ids in sign-in order and the active one. */
internal data class StoredIndex(val accounts: List<String>, val active: String?) {
    companion object {
        val Empty = StoredIndex(emptyList(), null)
    }
}

internal sealed interface IndexRead {
    data class Present(val index: StoredIndex) : IndexRead

    data object Missing : IndexRead

    /** Unparseable index; [recoveredIds] are account ids still recognizable in the raw bytes (for orphan cleanup). */
    data class Corrupted(val recoveredIds: Set<String>) : IndexRead
}

/**
 * The §3.2 secure-storage layout. Every value is UTF-8 JSON of at most [MAX_VALUE_BYTES] (AC-16).
 * Throws SecureStorageUnavailableException from [SecureStorage] unchanged.
 */
@Suppress("TooManyFunctions") // One read/write/remove per key kind of the §3.2 layout.
internal class AuthStore(private val storage: SecureStorage) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun isAvailable(): Boolean = storage.isAvailable()

    suspend fun readIndex(): IndexRead {
        val bytes = readOrCorrupted(INDEX_KEY) ?: return IndexRead.Missing
        val text = bytes.decodeToString()
        val index = parse(text)?.let { obj ->
            val accounts = (obj["accounts"] as? JsonArray)?.map { (it as? JsonPrimitive)?.content.orEmpty() }
            val active = (obj["active"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            accounts?.takeIf { ids -> ids.all { ACCOUNT_ID.matches(it) } && ids.toSet().size == ids.size }
                ?.let { StoredIndex(it, active?.takeIf { id -> id in it }) }
        }
        return index?.let { IndexRead.Present(it) }
            ?: IndexRead.Corrupted(ACCOUNT_ID_IN_TEXT.findAll(text).map { it.value }.toSet())
    }

    /** null if missing or corrupted. */
    suspend fun readCredential(id: String): StoredCredential? {
        val obj = readOrCorrupted(credentialKey(id))?.let { parse(it.decodeToString()) }
        return obj?.string("refresh_token")?.let { refresh ->
            StoredCredential(
                refreshToken = Secret(refresh),
                accessToken = obj.string("access_token")?.let(::Secret),
                accessExpiresAtMs = obj.long("access_expires_at_ms") ?: 0L,
                scope = obj.string("scope"),
            )
        }
    }

    /** null if missing or corrupted. */
    suspend fun readProfile(id: String): StoredProfile? {
        val obj = readOrCorrupted(profileKey(id))?.let { parse(it.decodeToString()) }
        return obj?.string("externalId")?.let { externalId ->
            StoredProfile(
                externalId = externalId,
                displayName = obj.string("displayName").orEmpty(),
                email = obj.string("email"),
                avatarUrl = obj.string("avatarUrl"),
            )
        }
    }

    suspend fun writeCredential(id: String, credential: StoredCredential) {
        storage.put(credentialKey(id), encodeCredential(credential))
    }

    suspend fun writeProfile(id: String, profile: StoredProfile) {
        storage.put(profileKey(id), encodeProfile(profile))
    }

    suspend fun writeIndex(index: StoredIndex) {
        val value = buildJsonObject {
            put("accounts", JsonArray(index.accounts.map(::JsonPrimitive)))
            put("active", index.active?.let(::JsonPrimitive) ?: JsonNull)
        }
        storage.put(INDEX_KEY, value.toString().encodeToByteArray().also(::checkSize))
    }

    suspend fun removeCredential(id: String) {
        storage.remove(credentialKey(id))
    }

    suspend fun removeProfile(id: String) {
        storage.remove(profileKey(id))
    }

    /** Deletion order after the index: credential → profile. */
    suspend fun removeAccountKeys(id: String) {
        storage.remove(credentialKey(id))
        storage.remove(profileKey(id))
    }

    suspend fun removeIndex() {
        storage.remove(INDEX_KEY)
    }

    private suspend fun readOrCorrupted(key: String): ByteArray? = try {
        storage.get(key)
    } catch (_: SecureStorageCorruptedException) {
        CORRUPTED
    }

    private fun parse(text: String): JsonObject? = try {
        json.parseToJsonElement(text).jsonObject
    } catch (_: IllegalArgumentException) {
        null
    }

    companion object {
        const val MAX_VALUE_BYTES = 1536
        const val INDEX_KEY = "auth.v1.index"
        private const val MAX_NAME_CHARS = 100
        private val CORRUPTED = byteArrayOf(0)
        private val ACCOUNT_ID = Regex("[0-9a-f]{32}")
        private val ACCOUNT_ID_IN_TEXT = Regex("(?<![0-9a-f])[0-9a-f]{32}(?![0-9a-f])")

        fun credentialKey(id: String): String = "auth.v1.credential.$id"

        fun profileKey(id: String): String = "auth.v1.profile.$id"

        /** Drops the access token if needed to fit (it is re-obtained by a refresh). */
        fun encodeCredential(credential: StoredCredential): ByteArray {
            fun encode(withAccess: Boolean) = buildJsonObject {
                put("refresh_token", credential.refreshToken.value)
                if (withAccess && credential.accessToken != null) {
                    put("access_token", credential.accessToken.value)
                    put("access_expires_at_ms", credential.accessExpiresAtMs)
                }
                credential.scope?.let { put("scope", it) }
            }.toString().encodeToByteArray()
            return encode(withAccess = true).takeIf { it.size <= MAX_VALUE_BYTES }
                ?: encode(withAccess = false).also(::checkSize)
        }

        /** Drops the avatar URL, then the email, then shortens the name until the encoded value fits. */
        fun fitProfile(profile: StoredProfile): StoredProfile = sequenceOf(
            profile,
            profile.copy(avatarUrl = null),
            profile.copy(avatarUrl = null, email = null),
            profile.copy(avatarUrl = null, email = null, displayName = profile.displayName.take(MAX_NAME_CHARS)),
        ).firstOrNull { encodeRaw(it).size <= MAX_VALUE_BYTES }
            ?: profile.copy(avatarUrl = null, email = null, displayName = "")

        fun encodeProfile(profile: StoredProfile): ByteArray = encodeRaw(fitProfile(profile)).also(::checkSize)

        private fun encodeRaw(p: StoredProfile) = buildJsonObject {
            put("externalId", p.externalId)
            put("displayName", p.displayName)
            put("email", p.email)
            put("avatarUrl", p.avatarUrl)
        }.toString().encodeToByteArray()

        private fun checkSize(bytes: ByteArray) {
            check(bytes.size <= MAX_VALUE_BYTES) { "Stored auth value exceeds $MAX_VALUE_BYTES bytes" }
        }
    }
}
