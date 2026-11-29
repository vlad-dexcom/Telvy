package tv.telvy.core.security

import android.content.Context
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.ProviderException
import javax.crypto.AEADBadTagException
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
        val blob = keystoreOperation("Encryption with the Keystore key failed") {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            cipher.updateAAD(key.encodeToByteArray())
            val sealed = cipher.doFinal(value)
            val iv = cipher.iv
            check(iv.size == IV_BYTES) { "Unexpected IV size" }
            byteArrayOf(FORMAT_VERSION) + iv + sealed
        }
        writeAtomically(fileFor(key), blob)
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
        keystoreOperation("Decryption with the Keystore key failed") {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(TAG_BITS, data, 1, IV_BYTES))
            cipher.updateAAD(key.encodeToByteArray())
            try {
                cipher.doFinal(data, 1 + IV_BYTES, data.size - 1 - IV_BYTES)
            } catch (e: AEADBadTagException) {
                // Only a failed tag check means tampering/wrong key name; anything else is a Keystore failure.
                throw SecureStorageCorruptedException("Secure storage entry failed authentication", e)
            }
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

    /**
     * Runs a Keystore-backed cipher operation. Android Keystore reports failures as [GeneralSecurityException] or as
     * the unchecked [ProviderException] (and some devices as [IllegalStateException]); all of them mean the backend is
     * unusable right now, not that the data is corrupted.
     */
    private inline fun <T> keystoreOperation(message: String, block: () -> T): T = try {
        block()
    } catch (e: GeneralSecurityException) {
        throw SecureStorageUnavailableException(message, e)
    } catch (e: ProviderException) {
        throw SecureStorageUnavailableException(message, e)
    } catch (e: IllegalStateException) {
        throw SecureStorageUnavailableException(message, e)
    }

    private fun fileFor(key: String): File = File(directory, Crypto.sha256(key.encodeToByteArray()).toHexString())

    private fun writeAtomically(target: File, bytes: ByteArray) {
        try {
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create $directory")
            val temp = File.createTempFile("entry", ".tmp", directory)
            try {
                FileOutputStream(temp).use { out ->
                    out.write(bytes)
                    // Durable before the rename, so a power loss cannot leave an empty entry behind.
                    out.fd.sync()
                }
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
