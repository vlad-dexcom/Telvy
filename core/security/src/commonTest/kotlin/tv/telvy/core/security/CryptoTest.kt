package tv.telvy.core.security

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal fun String.hex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

internal fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

class CryptoTest {
    private val key = Crypto.randomBytes(Crypto.AES_KEY_BYTES)
    private val plaintext = "refresh-token-value".encodeToByteArray()
    private val aad = "account-1".encodeToByteArray()

    @Test
    fun ac12_aesGcmRoundTripsAndUsesFreshIv() {
        val first = Crypto.aesGcmEncrypt(key, plaintext, aad)
        val second = Crypto.aesGcmEncrypt(key, plaintext, aad)
        assertContentEquals(plaintext, Crypto.aesGcmDecrypt(key, first, aad))
        assertContentEquals(plaintext, Crypto.aesGcmDecrypt(key, second, aad))
        assertFalse(first.contentEquals(second))
        assertFalse(first.copyOfRange(1, 13).contentEquals(second.copyOfRange(1, 13)))
        assertTrue(first.size == 1 + 12 + plaintext.size + 16)
        assertTrue(first[0] == 1.toByte())
        assertContentEquals(ByteArray(0), Crypto.aesGcmDecrypt(key, Crypto.aesGcmEncrypt(key, ByteArray(0))))
    }

    @Test
    fun ac13_aesGcmRejectsTamperingWrongKeyWrongAadAndTruncation() {
        val data = Crypto.aesGcmEncrypt(key, plaintext, aad)
        val flipped = data.copyOf().also { it[20] = (it[20].toInt() xor 0x01).toByte() }
        assertFailsWith<CryptoException> { Crypto.aesGcmDecrypt(key, flipped, aad) }
        assertFailsWith<CryptoException> { Crypto.aesGcmDecrypt(Crypto.randomBytes(32), data, aad) }
        assertFailsWith<CryptoException> { Crypto.aesGcmDecrypt(key, data, "account-2".encodeToByteArray()) }
        assertFailsWith<CryptoException> { Crypto.aesGcmDecrypt(key, data.copyOf(data.size - 1), aad) }
        assertFailsWith<CryptoException> { Crypto.aesGcmDecrypt(key, data.copyOf(10), aad) }
        assertFailsWith<CryptoException> { Crypto.aesGcmDecrypt(key, ByteArray(0), aad) }
        assertFailsWith<CryptoException> { Crypto.aesGcmDecrypt(key.copyOf(16), data, aad) }
        val wrongVersion = data.copyOf().also { it[0] = 2 }
        assertFailsWith<CryptoException> { Crypto.aesGcmDecrypt(key, wrongVersion, aad) }
    }

    @Test
    fun ac14_ed25519VerifiesRfc8032Vectors() {
        rfc8032Vectors.forEach { (pk, msg, sig) -> assertTrue(Crypto.ed25519Verify(pk.hex(), msg.hex(), sig.hex())) }
    }

    @Test
    fun ac15_ed25519RejectsInvalidInput() {
        val (pkHex, msgHex, sigHex) = rfc8032Vectors[2]
        val pk = pkHex.hex()
        val msg = msgHex.hex()
        val sig = sigHex.hex()
        assertFalse(Crypto.ed25519Verify(pk, msg + 0x00, sig), "modified message")
        assertFalse(Crypto.ed25519Verify(pk, byteArrayOf(0xaf.toByte(), 0x83.toByte()), sig), "modified message")
        assertFalse(Crypto.ed25519Verify(pk, msg, sig.copyOf().also { it[5] = (it[5] + 1).toByte() }), "sig R")
        assertFalse(Crypto.ed25519Verify(pk, msg, sig.copyOf().also { it[40] = (it[40] + 1).toByte() }), "sig S")
        assertFalse(Crypto.ed25519Verify(rfc8032Vectors[0].first.hex(), msg, sig), "wrong public key")
        assertFalse(Crypto.ed25519Verify(pk.copyOf(31), msg, sig), "short public key")
        assertFalse(Crypto.ed25519Verify(pk + 0, msg, sig), "long public key")
        assertFalse(Crypto.ed25519Verify(pk, msg, sig.copyOf(63)), "short signature")
        assertFalse(Crypto.ed25519Verify(pk, msg, sig + 0), "long signature")
        assertFalse(Crypto.ed25519Verify(ByteArray(0), msg, ByteArray(0)), "empty")
        assertFalse(Crypto.ed25519Verify(pk, msg, nonCanonical(sig)), "non-canonical S + L")
    }

    @Test
    fun ac16_sha256MatchesNistVectors() {
        assertTrue(
            Crypto.sha256(ByteArray(0)).toHex() == "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
        )
        assertTrue(
            Crypto.sha256("abc".encodeToByteArray()).toHex() ==
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
        )
    }

    @Test
    fun randomBytesHasRequestedSize() {
        assertTrue(Crypto.randomBytes(16).size == 16)
        assertFalse(Crypto.randomBytes(32).contentEquals(Crypto.randomBytes(32)))
    }

    /** Returns the signature with S replaced by S + L (little-endian), which is the same scalar mod L. */
    private fun nonCanonical(signature: ByteArray): ByteArray {
        val order = "edd3f55c1a631258d69cf7a2def9de1400000000000000000000000000000010".hex()
        val result = signature.copyOf()
        var carry = 0
        for (i in 0 until 32) {
            val sum = (signature[32 + i].toInt() and 0xff) + (order[i].toInt() and 0xff) + carry
            result[32 + i] = sum.toByte()
            carry = sum shr 8
        }
        check(carry == 0)
        return result
    }

    private companion object {
        val rfc8032Vectors = listOf(
            Triple(
                "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a",
                "",
                "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46b" +
                    "d25bf5f0595bbe24655141438e7a100b",
            ),
            Triple(
                "3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c",
                "72",
                "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da085ac1e43e15996e458f3613d0f11d8c" +
                    "387b2eaeb4302aeeb00d291612bb0c00",
            ),
            Triple(
                "fc51cd8e6218a1a38da47ed00230f0580816ed13ba3303ac5deb911548908025",
                "af82",
                "6291d657deec24024827e69c3abe01a30ce548a284743a445e3680d7db5ac3ac18ff9b538d16f290ae67f760984dc659" +
                    "4a7c15e9716ed28dc027beceea1ec40a",
            ),
        )
    }
}
