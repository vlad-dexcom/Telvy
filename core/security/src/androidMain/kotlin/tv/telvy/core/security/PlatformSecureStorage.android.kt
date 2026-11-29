package tv.telvy.core.security

import android.content.Context
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM with a non-exportable Android Keystore key (StrongBox when available). One encrypted file per key in
 * `noBackupFilesDir/secure_storage/`, named by the hex SHA-256 of the key; the key name is the AAD.
 */
public actual class PlatformSecureStorage internal constructor(
    private val directory: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val keyProvider: SecretKeyProvider,
) : SecureStorage {
    public constructor(context: Context) : this(
        directory = File(context.noBackupFilesDir, "secure_storage"),
        keyProvider = AndroidKeystoreKeyProvider(context.applicationContext),
    )

    private val mutex = Mutex()

    override suspend fun put(key: String, value: ByteArray): Unit = io {
        val secretKey = secretKey()
        val cipher = initCipher(Cipher.ENCRYPT_MODE, secretKey, iv = null)
        cipher.updateAAD(key.encodeToByteArray())
        val sealed = try {
            cipher.doFinal(value)
        } catch (e: GeneralSecurityException) {
            throw SecureStorageUnavailableException("Encryption failed", e)
        }
        val iv = cipher.iv
        check(iv.size == IV_BYTES) { "Unexpected IV size" }
        writeAtomically(fileFor(key), byteArrayOf(FORMAT_VERSION) + iv + sealed)
    }

    override suspend fun get(key: String): ByteArray? = io {
        val secretKey = secretKey()
        val file = fileFor(key)
        if (!file.exists()) return@io null
        val data = try {
            Files.readAllBytes(file.toPath())
        } catch (e: IOException) {
            throw SecureStorageUnavailableException("Cannot read secure storage", e)
        }
        if (data.size < 1 + IV_BYTES + TAG_BYTES || data[0] != FORMAT_VERSION) {
            throw SecureStorageCorruptedException("Malformed secure storage entry")
        }
        val cipher = initCipher(Cipher.DECRYPT_MODE, secretKey, iv = data.copyOfRange(1, 1 + IV_BYTES))
        cipher.updateAAD(key.encodeToByteArray())
        try {
            cipher.doFinal(data, 1 + IV_BYTES, data.size - 1 - IV_BYTES)
        } catch (e: GeneralSecurityException) {
            throw SecureStorageCorruptedException("Secure storage entry failed authentication", e)
        }
    }

    override suspend fun remove(key: String): Unit = io {
        secretKey()
        val file = fileFor(key)
        if (file.exists() && !file.delete()) {
            throw SecureStorageUnavailableException("Cannot delete secure storage entry")
        }
    }

    override suspend fun isAvailable(): Boolean = io {
        try {
            secretKey()
            true
        } catch (_: SecureStorageUnavailableException) {
            false
        }
    }

    // detekt 1.23 (Kotlin 2.0.21) cannot read the metadata of kotlinx-coroutines built with Kotlin 2.4, so with type
    // resolution it misses the suspend call to withContext.
    @Suppress("RedundantSuspendModifier")
    private suspend fun <T> io(block: () -> T): T = withContext(ioDispatcher) { mutex.withLock { block() } }

    @Suppress("TooGenericExceptionCaught")
    private fun secretKey(): SecretKey = try {
        keyProvider.key()
    } catch (e: Exception) {
        throw SecureStorageUnavailableException("Android Keystore is unavailable", e)
    }

    private fun initCipher(mode: Int, key: SecretKey, iv: ByteArray?): Cipher = try {
        Cipher.getInstance(TRANSFORMATION).apply {
            if (iv == null) init(mode, key) else init(mode, key, GCMParameterSpec(TAG_BITS, iv))
        }
    } catch (e: GeneralSecurityException) {
        throw SecureStorageUnavailableException("Cannot initialise cipher with the Keystore key", e)
    }

    private fun fileFor(key: String): File = File(directory, Crypto.sha256(key.encodeToByteArray()).toHexString())

    private fun writeAtomically(target: File, bytes: ByteArray) {
        try {
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create $directory")
            val temp = File.createTempFile("entry", ".tmp", directory)
            try {
                temp.writeBytes(bytes)
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } finally {
                temp.delete()
            }
        } catch (e: IOException) {
            throw SecureStorageUnavailableException("Cannot write secure storage", e)
        }
    }

    private companion object {
        const val FORMAT_VERSION: Byte = 1
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        const val TAG_BYTES = TAG_BITS / 8
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
