package tv.telvy.core.security

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class Argon2Test {
    /** settings-feature AC-23: `argon2idRaw` matches the RFC 9106 §5.3 Argon2id test vector (p = 4, K, X). */
    @Test
    fun ac23Rfc9106Vector() {
        val tag = argon2idRaw(
            password = ByteArray(32) { 0x01 },
            salt = ByteArray(16) { 0x02 },
            params = Argon2Params(memoryKiB = 32, iterations = 3, parallelism = 4),
            outputBytes = 32,
            secret = ByteArray(8) { 0x03 },
            associatedData = ByteArray(12) { 0x04 },
        )
        assertEquals("0d640df58d78766c08c037a34a8b53c9d01ef0452d75b65eb52520e96b01e659", tag.toHex())
    }

    /**
     * settings-feature AC-23: `Crypto.argon2id` with `Argon2Params.DEFAULT` matches the reference implementation
     * (phc-winner-argon2 CLI 20190702), produced with:
     * `printf '%s' 'correct horse Ж€😀' | argon2 telvy-salt-16byt -id -t 2 -k 19456 -p 1 -l 32 -r`
     */
    @Test
    fun ac23DefaultParamsMatchReferenceCli() {
        val key = Crypto.argon2id(
            "correct horse Ж€😀".toCharArray(),
            "telvy-salt-16byt".encodeToByteArray(),
            Argon2Params.DEFAULT,
        )
        assertEquals("cb5b9fd575136172bbcfda5236f81fe1aa19a8554327e9012faabd521630c148", key.toHex())
    }

    /** settings-feature AC-23: parameters outside `isAllowed` are rejected before deriving. */
    @Test
    fun ac23RejectsParamsOutsideBounds() {
        val salt = ByteArray(16)
        listOf(
            Argon2Params(19_455, 2, 1),
            Argon2Params(65_537, 2, 1),
            Argon2Params(19_456, 1, 1),
            Argon2Params(19_456, 5, 1),
            Argon2Params(19_456, 2, 2),
            // Would take minutes and gigabytes if it were derived.
            Argon2Params(Int.MAX_VALUE, Int.MAX_VALUE, 1),
        ).forEach { params ->
            assertFailsWith<CryptoException>(params.toString()) { Crypto.argon2id("pw".toCharArray(), salt, params) }
        }
        assertEquals(true, Argon2Params.isAllowed(Argon2Params(65_536, 4, 1)))
        assertEquals(true, Argon2Params.isAllowed(Argon2Params.DEFAULT))
        assertEquals(Argon2Params(19_456, 2, 1), Argon2Params.DEFAULT)
    }

    @Test
    fun ac23EncodesPasswordAsUtf8() {
        assertContentEquals("aЖ€😀".encodeToByteArray(), encodeUtf8("aЖ€😀".toCharArray()))
    }
}
