package tv.telvy.core.security

import com.github.javakeyring.Keyring
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tv.telvy.core.common.Log
import java.util.Base64

/**
 * OS keyring via java-keyring. Values are Base64-encoded and split into entries small enough for the Windows
 * Credential Manager blob limit (2560 bytes, UTF-16): the head entry `key` holds `v1:<slot>:<count>:<chunk0>`, further
 * chunks live under `key#<slot>#<i>` with `slot` ∈ {a, b}. A write fills the inactive slot, then switches the head
 * (the commit point), then best-effort deletes the other slot. Entry names are deterministic, so `remove` can always
 * erase every chunk even after a crash or a failed cleanup. Nothing is written to disk by Telvy.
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
        val slot = otherSlot(previous?.slot)
        val chunks = Base64.getEncoder().encodeToString(value).chunked(CHUNK_CHARS).ifEmpty { listOf("") }
        for (i in 1 until chunks.size) keyring.set(serviceName, chunkAccount(key, slot, i), chunks[i])
        keyring.set(serviceName, key, "$VERSION:$slot:${chunks.size}:${chunks[0]}")
        // Committed: leftovers are only unreachable garbage now, so a failed cleanup must not fail the put.
        val failures = deleteChunks(keyring, key, otherSlot(slot), from = 1) +
            deleteChunks(keyring, key, slot, from = chunks.size)
        if (failures.isNotEmpty()) {
            Log.w(TAG, failures.first()) { "Stale secure storage chunks could not be deleted; remove() retries them" }
        }
    }

    override suspend fun get(key: String): ByteArray? = withBackend { keyring ->
        val head = readHead(keyring, key, strict = true) ?: return@withBackend null
        val encoded = buildString {
            append(head.firstChunk)
            for (i in 1 until head.count) {
                append(
                    keyring.get(serviceName, chunkAccount(key, head.slot, i))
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

    /** Deletes the head and every possible chunk of both slots; throws if any entry could not be deleted. */
    override suspend fun remove(key: String): Unit = withBackend { keyring ->
        val failures = deleteEntry(keyring, key) +
            deleteChunks(keyring, key, SLOT_A, from = 1) +
            deleteChunks(keyring, key, SLOT_B, from = 1)
        if (failures.isNotEmpty()) {
            throw SecureStorageUnavailableException("Secure storage entry could not be fully erased", failures.first())
        }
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
            } catch (e: SecureStorageUnavailableException) {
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

    private class Head(val slot: String, val count: Int, val firstChunk: String)

    private fun readHead(keyring: KeyringBackend, key: String, strict: Boolean): Head? {
        val raw = keyring.get(serviceName, key) ?: return null
        val parts = raw.split(':', limit = HEAD_FIELDS)
        val count = parts.getOrNull(HEAD_COUNT)?.toIntOrNull()
        val valid = parts.size == HEAD_FIELDS && parts[HEAD_VERSION] == VERSION &&
            parts[HEAD_SLOT] in SLOTS && count != null && count in 1..MAX_CHUNKS
        return when {
            valid -> Head(parts[HEAD_SLOT], count, parts[HEAD_CHUNK])
            strict -> throw SecureStorageCorruptedException("Malformed secure storage entry")
            else -> null
        }
    }

    /** Deletes chunks `from until MAX_CHUNKS` of [slot]; returns the failures instead of throwing. */
    private fun deleteChunks(keyring: KeyringBackend, key: String, slot: String, from: Int): List<Exception> =
        (from until MAX_CHUNKS).flatMap { deleteEntry(keyring, chunkAccount(key, slot, it)) }

    @Suppress("TooGenericExceptionCaught")
    private fun deleteEntry(keyring: KeyringBackend, account: String): List<Exception> = try {
        keyring.delete(serviceName, account)
        emptyList()
    } catch (e: Exception) {
        listOf(e)
    }

    internal companion object {
        /** Base64 characters per entry: (1200 + header) UTF-16 code units stay below the 2560-byte WinCred blob. */
        const val CHUNK_CHARS = 1200
        const val MAX_VALUE_BYTES = 16 * 1024
        private const val MAX_CHUNKS = (MAX_VALUE_BYTES * 4 / 3 + 4) / CHUNK_CHARS + 1
        private const val VERSION = "v1"
        private const val HEAD_FIELDS = 4
        private const val HEAD_VERSION = 0
        private const val HEAD_SLOT = 1
        private const val HEAD_COUNT = 2
        private const val HEAD_CHUNK = 3
        const val SLOT_A = "a"
        const val SLOT_B = "b"
        private val SLOTS = setOf(SLOT_A, SLOT_B)
        private const val TAG = "SecureStorage"
    }
}

private fun otherSlot(slot: String?): String = if (slot == PlatformSecureStorage.SLOT_A) {
    PlatformSecureStorage.SLOT_B
} else {
    PlatformSecureStorage.SLOT_A
}

private fun chunkAccount(key: String, slot: String, index: Int) = "$key#$slot#$index"
