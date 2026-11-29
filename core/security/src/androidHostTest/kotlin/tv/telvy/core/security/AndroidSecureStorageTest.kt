package tv.telvy.core.security

import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import java.security.ProviderException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AndroidSecureStorageTest {
    private val directory: File = Files.createTempDirectory("secure-storage-test").toFile()
    private val softwareKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val storage = PlatformSecureStorage(File(directory, "secure_storage")) { softwareKey }
    private val secret = "1//refresh-token-PLAINTEXT-MARKER"

    @AfterTest
    fun cleanUp() {
        directory.deleteRecursively()
    }

    private fun storedFiles(): List<File> = directory.walkTopDown().filter { it.isFile }.toList()

    @Test
    fun ac17StoredFileDoesNotContainPlaintextAndGetReturnsValue() = runTest {
        storage.putString("account-1", secret)
        val files = storedFiles()
        assertEquals(1, files.size)
        val raw = files.single().readBytes()
        assertFalse(String(raw, Charsets.ISO_8859_1).contains("PLAINTEXT-MARKER"))
        assertFalse(files.single().name.contains("account-1"))
        assertEquals(secret, storage.getString("account-1"))
        assertTrue(storage.isAvailable())
    }

    @Test
    fun ac17OverwriteAndRemove() = runTest {
        storage.putString("k", "one")
        storage.putString("k", "two")
        assertEquals("two", storage.getString("k"))
        assertEquals(1, storedFiles().size)
        storage.remove("k")
        assertNull(storage.get("k"))
        assertTrue(storedFiles().isEmpty())
    }

    @Test
    fun ac17TamperedFileRaisesCorrupted() = runTest {
        storage.putString("account-1", secret)
        val file = storedFiles().single()
        val bytes = file.readBytes()
        bytes[bytes.size - 5] = (bytes[bytes.size - 5].toInt() xor 0x01).toByte()
        file.writeBytes(bytes)
        assertFailsWith<SecureStorageCorruptedException> { storage.get("account-1") }
        file.writeBytes(bytes.copyOf(8))
        assertFailsWith<SecureStorageCorruptedException> { storage.get("account-1") }
    }

    @Test
    fun ac17BlobCopiedToAnotherKeyFailsAad() = runTest {
        storage.putString("account-1", secret)
        storage.putString("account-2", "other")
        val (first, second) = listOf("account-1", "account-2").map { name ->
            storedFiles().single { it.name == Crypto.sha256(name.encodeToByteArray()).toHex() }
        }
        first.copyTo(second, overwrite = true)
        assertFailsWith<SecureStorageCorruptedException> { storage.get("account-2") }
        assertContentEquals(secret.encodeToByteArray(), storage.get("account-1"))
    }

    @Test
    fun ac18KeystoreFailureRefusesWithoutWritingFiles() = runTest {
        val broken = PlatformSecureStorage(File(directory, "secure_storage")) { error("Keystore unavailable") }
        assertFailsWith<SecureStorageUnavailableException> { broken.putString("account-1", secret) }
        assertFailsWith<SecureStorageUnavailableException> { broken.get("account-1") }
        assertFailsWith<SecureStorageUnavailableException> { broken.remove("account-1") }
        assertFalse(broken.isAvailable())
        assertTrue(storedFiles().isEmpty())
    }

    @Test
    fun ac18KeystoreProviderExceptionIsUnavailableNotCorrupted() = runTest {
        storage.putString("account-1", secret)
        val failingKey = object : SecretKey {
            override fun getAlgorithm() = "AES"

            override fun getFormat() = "RAW"

            override fun getEncoded(): ByteArray = throw ProviderException("Keystore operation failed")
        }
        val flaky = PlatformSecureStorage(File(directory, "secure_storage")) { failingKey }
        assertFailsWith<SecureStorageUnavailableException> { flaky.get("account-1") }
        assertFailsWith<SecureStorageUnavailableException> { flaky.putString("account-2", secret) }
        assertEquals(1, storedFiles().size)
        assertEquals(secret, storage.getString("account-1"))
    }

    @Test
    fun ac18NonAuthenticationCipherFailureIsUnavailableNotCorrupted() = runTest {
        storage.putString("account-1", secret)
        val wrongTypeKey = SecretKeySpec(ByteArray(32), "HmacSHA256")
        val broken = PlatformSecureStorage(File(directory, "secure_storage")) { wrongTypeKey }
        assertFailsWith<SecureStorageUnavailableException> { broken.get("account-1") }
    }

    @Test
    fun ac17WrongKeyIsCorrupted() = runTest {
        storage.putString("account-1", secret)
        val otherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val other = PlatformSecureStorage(File(directory, "secure_storage")) { otherKey }
        assertFailsWith<SecureStorageCorruptedException> { other.get("account-1") }
    }
}
