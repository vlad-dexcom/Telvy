package tv.telvy.core.testing

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tv.telvy.core.security.SecureStorage
import tv.telvy.core.security.SecureStorageUnavailableException

/** Test only: keeps values in memory (copies on put/get, so callers cannot mutate stored data). */
public class InMemorySecureStorage : SecureStorage {
    private val mutex = Mutex()
    private val values = mutableMapOf<String, ByteArray>()

    override suspend fun put(key: String, value: ByteArray): Unit = mutex.withLock { values[key] = value.copyOf() }

    override suspend fun get(key: String): ByteArray? = mutex.withLock { values[key]?.copyOf() }

    override suspend fun remove(key: String): Unit = mutex.withLock { values.remove(key) }

    override suspend fun isAvailable(): Boolean = true
}

/** Always refuses, like a device without Keystore or a desktop without an OS keyring. */
public class UnavailableSecureStorage : SecureStorage {
    override suspend fun put(key: String, value: ByteArray): Unit = refuse()

    override suspend fun get(key: String): ByteArray? = refuse()

    override suspend fun remove(key: String): Unit = refuse()

    override suspend fun isAvailable(): Boolean = false

    private fun refuse(): Nothing = throw SecureStorageUnavailableException("Secure storage is unavailable")
}
