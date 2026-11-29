package tv.telvy.core.security

/** Storage for secrets (tokens, pairing keys). Implementations never fall back to plaintext. */
public interface SecureStorage {
    /** All methods throw SecureStorageUnavailableException if no secure backend exists — never a plaintext fallback. */
    public suspend fun put(key: String, value: ByteArray)

    public suspend fun get(key: String): ByteArray?

    public suspend fun remove(key: String)

    public suspend fun isAvailable(): Boolean
}

public suspend fun SecureStorage.putString(key: String, value: String) {
    put(key, value.encodeToByteArray())
}

public suspend fun SecureStorage.getString(key: String): String? = get(key)?.decodeToString()

/** No secure backend (Keystore/OS keyring) is usable; the secret was not stored or read. */
public class SecureStorageUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Stored data failed authentication or could not be parsed. */
public class SecureStorageCorruptedException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Platform implementation; constructors differ per platform. */
public expect class PlatformSecureStorage : SecureStorage
