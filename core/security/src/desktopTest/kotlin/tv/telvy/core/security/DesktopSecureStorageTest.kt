package tv.telvy.core.security

import com.github.javakeyring.BackendNotSupportedException
import com.github.javakeyring.PasswordAccessException
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppDirectories
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class FakeKeyring : KeyringBackend {
    val entries = mutableMapOf<Pair<String, String>, String>()

    override fun get(service: String, account: String): String? = entries[service to account]

    override fun set(service: String, account: String, value: String) {
        // Windows Credential Manager: CRED_MAX_CREDENTIAL_BLOB_SIZE = 2560 bytes of UTF-16LE.
        check(value.toByteArray(Charsets.UTF_16LE).size <= 2560) { "WinCred blob limit exceeded" }
        entries[service to account] = value
    }

    override fun delete(service: String, account: String) {
        entries.remove(service to account)
    }
}

private class ThrowingKeyring : KeyringBackend {
    override fun get(service: String, account: String): String? = throw PasswordAccessException("locked")

    override fun set(service: String, account: String, value: String) = throw PasswordAccessException("locked")

    override fun delete(service: String, account: String) = throw PasswordAccessException("locked")
}

class DesktopSecureStorageTest {
    private val keyring = FakeKeyring()
    private val storage = PlatformSecureStorage("tv.telvy.test") { keyring }

    @Test
    fun ac19_roundTripAndRemove() = runTest {
        assertTrue(storage.isAvailable())
        assertNull(storage.get("account-1"))
        storage.putString("account-1", "refresh-token")
        assertEquals("refresh-token", storage.getString("account-1"))
        assertFalse(keyring.entries.values.any { "refresh-token" in it }, "value must be Base64-encoded")
        assertTrue(keyring.entries.keys.all { it.first == "tv.telvy.test" })
        storage.putString("account-1", "rotated")
        assertEquals("rotated", storage.getString("account-1"))
        storage.remove("account-1")
        assertNull(storage.get("account-1"))
        assertTrue(keyring.entries.isEmpty())
        storage.remove("missing")
        storage.put("empty", ByteArray(0))
        assertContentEquals(ByteArray(0), storage.get("empty"))
    }

    @Test
    fun ac20_unsupportedOrThrowingBackendRefusesAndWritesNoFiles() = runTest {
        val home = Files.createTempDirectory("telvy-home")
        val previousHome = System.getProperty("user.home")
        System.setProperty("user.home", home.toString())
        try {
            val unsupported = PlatformSecureStorage("svc") { throw BackendNotSupportedException("no keyring") }
            val throwing = PlatformSecureStorage("svc") { ThrowingKeyring() }
            for (refusing in listOf(unsupported, throwing)) {
                assertFailsWith<SecureStorageUnavailableException> { refusing.putString("k", "secret") }
                assertFailsWith<SecureStorageUnavailableException> { refusing.get("k") }
                assertFailsWith<SecureStorageUnavailableException> { refusing.remove("k") }
            }
            assertFalse(unsupported.isAvailable())
            assertFalse(Files.exists(AppDirectories.dataDir))
            Files.walk(home).use { paths -> assertEquals(listOf(home), paths.toList()) }
        } finally {
            System.setProperty("user.home", previousHome)
            home.toFile().deleteRecursively()
        }
    }

    @Test
    fun ac36_largeValuesAreSplitBelowTheWindowsCredentialLimit() = runTest {
        val value = Crypto.randomBytes(10_000)
        storage.put("bundle", value)
        assertTrue(keyring.entries.size > 1)
        assertContentEquals(value, storage.get("bundle"))

        storage.put("bundle", byteArrayOf(1, 2, 3))
        assertEquals(1, keyring.entries.size, "chunks of the previous value are deleted")
        assertContentEquals(byteArrayOf(1, 2, 3), storage.get("bundle"))

        storage.put("bundle", value)
        storage.remove("bundle")
        assertTrue(keyring.entries.isEmpty())
    }

    @Test
    fun ac36_oversizeValueIsRejectedWithClearError() = runTest {
        val error = assertFailsWith<IllegalArgumentException> {
            storage.put("bundle", ByteArray(PlatformSecureStorage.MAX_VALUE_BYTES + 1))
        }
        assertTrue("limited to" in error.message.orEmpty())
        assertTrue(keyring.entries.isEmpty())
        storage.put("bundle", ByteArray(PlatformSecureStorage.MAX_VALUE_BYTES))
        assertEquals(PlatformSecureStorage.MAX_VALUE_BYTES, storage.get("bundle")?.size)
    }

    @Test
    fun ac36_missingChunkOrMalformedHeadIsCorrupted() = runTest {
        storage.put("bundle", Crypto.randomBytes(5_000))
        keyring.entries.keys.first { '#' in it.second }.let(keyring.entries::remove)
        assertFailsWith<SecureStorageCorruptedException> { storage.get("bundle") }
        keyring.entries["tv.telvy.test" to "other"] = "not-a-head"
        assertFailsWith<SecureStorageCorruptedException> { storage.get("other") }
    }

    @Test
    fun javaKeyringNotFoundMessagesAreRecognised() {
        listOf(
            "No stored credentials match svc account: k",
            "Password is not in wallet",
            "Error code 1168",
            "No password to delete. No stored credentials match svc account: k",
        ).forEach { assertTrue(isNotFound(PasswordAccessException(it)), it) }
        listOf("Error code 5", "Error code 11680", "Failed to get credential. -25308", "locked")
            .forEach { assertFalse(isNotFound(PasswordAccessException(it)), it) }
    }
}
