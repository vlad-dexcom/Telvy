package tv.telvy.core.security

import com.github.javakeyring.Keyring
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Base64

/**
 * OS keyring via java-keyring. Values are Base64-encoded and split into entries small enough for the Windows
 * Credential Manager blob limit (2560 bytes, UTF-16): the head entry `key` holds `v1:<generation>:<count>:<chunk0>`,
 * further chunks live under `key#<generation>#<i>`. A new generation is written before the head is switched, so a
 * reader never mixes chunks of two writes. Nothing is written to disk by Telvy.
 */
public actual class PlatformSecureStorage internal constructor(
    private val serviceName: String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val backendFactory: () -> KeyringBackend,
) : SecureStorage {
    public constructor(serviceName: String = "tv.telvy.desktop") : this(
        serviceName,
        backendFactory = { JavaKeyringBackend(Keyring.create()) },
    )

    private val mutex = Mutex()
    private var backend: KeyringBackend? = null

    override suspend fun put(key: String, value: ByteArray): Unit = withBackend { keyring ->
        require(value.size <= MAX_VALUE_BYTES) { "Secure storage values are limited to $MAX_VALUE_BYTES bytes" }
        val previous = readHead(keyring, key, strict = false)
        val chunks = Base64.getEncoder().encodeToString(value).chunked(CHUNK_CHARS).ifEmpty { listOf("") }
        val generation = Crypto.randomBytes(GENERATION_BYTES).toHexString()
        for (i in 1 until chunks.size) keyring.set(serviceName, chunkAccount(key, generation, i), chunks[i])
        keyring.set(serviceName, key, "$VERSION:$generation:${chunks.size}:${chunks[0]}")
        previous?.let { deleteChunks(keyring, key, it) }
    }

    override suspend fun get(key: String): ByteArray? = withBackend { keyring ->
        val head = readHead(keyring, key, strict = true) ?: return@withBackend null
        val encoded = buildString {
            append(head.firstChunk)
            for (i in 1 until head.count) {
                append(
                    keyring.get(serviceName, chunkAccount(key, head.generation, i))
                        ?: throw SecureStorageCorruptedException("Secure storage entry is incomplete"),
                )
            }
        }
        try {
            Base64.getDecoder().decode(encoded)
        } catch (e: IllegalArgumentException) {
            throw SecureStorageCorruptedException("Secure storage entry is not valid Base64", e)
        }
    }

    override suspend fun remove(key: String): Unit = withBackend { keyring ->
        val head = readHead(keyring, key, strict = false)
        keyring.delete(serviceName, key)
        head?.let { deleteChunks(keyring, key, it) }
    }

    override suspend fun isAvailable(): Boolean = withContext(ioDispatcher) {
        mutex.withLock {
            try {
                backend()
                true
            } catch (_: SecureStorageUnavailableException) {
                false
            }
        }
    }

    // detekt 1.23 (Kotlin 2.0.21) cannot read kotlinx-coroutines metadata built with Kotlin 2.4, so with type
    // resolution it misses the suspend call to withContext.
    @Suppress("TooGenericExceptionCaught", "RedundantSuspendModifier")
    private suspend fun <T> withBackend(block: (KeyringBackend) -> T): T = withContext(ioDispatcher) {
        mutex.withLock {
            val keyring = backend()
            try {
                block(keyring)
            } catch (e: SecureStorageCorruptedException) {
                throw e
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (e: Exception) {
                throw SecureStorageUnavailableException("OS keyring operation failed", e)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun backend(): KeyringBackend = backend ?: try {
        backendFactory().also { backend = it }
    } catch (e: Exception) {
        throw SecureStorageUnavailableException("No OS keyring is available", e)
    }

    private class Head(val generation: String, val count: Int, val firstChunk: String)

    private fun readHead(keyring: KeyringBackend, key: String, strict: Boolean): Head? {
        val raw = keyring.get(serviceName, key) ?: return null
        val parts = raw.split(':', limit = HEAD_FIELDS)
        val count = parts.getOrNull(HEAD_COUNT)?.toIntOrNull()
        val valid = parts.size == HEAD_FIELDS && parts[HEAD_VERSION] == VERSION &&
            parts[HEAD_GENERATION].matches(GENERATION) && count != null && count in 1..MAX_CHUNKS
        return when {
            valid -> Head(parts[HEAD_GENERATION], count, parts[HEAD_CHUNK])
            strict -> throw SecureStorageCorruptedException("Malformed secure storage entry")
            else -> null
        }
    }

    private fun deleteChunks(keyring: KeyringBackend, key: String, head: Head) {
        for (i in 1 until head.count) keyring.delete(serviceName, chunkAccount(key, head.generation, i))
    }

    private fun chunkAccount(key: String, generation: String, index: Int) = "$key#$generation#$index"

    internal companion object {
        /** Base64 characters per entry: (1200 + header) UTF-16 code units stay below the 2560-byte WinCred blob. */
        const val CHUNK_CHARS = 1200
        const val MAX_VALUE_BYTES = 16 * 1024
        private const val MAX_CHUNKS = (MAX_VALUE_BYTES * 4 / 3 + 4) / CHUNK_CHARS + 1
        private const val VERSION = "v1"
        private const val HEAD_FIELDS = 4
        private const val HEAD_VERSION = 0
        private const val HEAD_GENERATION = 1
        private const val HEAD_COUNT = 2
        private const val HEAD_CHUNK = 3
        private const val GENERATION_BYTES = 8
        private val GENERATION = Regex("[0-9a-f]{16}")
    }
}
