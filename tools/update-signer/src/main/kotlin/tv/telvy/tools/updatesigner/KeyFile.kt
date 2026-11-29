package tv.telvy.tools.updatesigner

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.math.ec.rfc8032.Ed25519
import tv.telvy.core.security.Crypto
import tv.telvy.core.security.CryptoException
import java.nio.CharBuffer
import kotlin.io.encoding.Base64

/**
 * Encrypted key file (updater spec §3.4, §7 decision 11). Text format, `\n` line endings:
 * ```
 * <HEADER>
 * Base64(salt, 16 bytes)
 * Base64(Crypto.aesGcmEncrypt(argon2id(passphrase, salt), seed32, aad = HEADER))
 * ```
 * Argon2id v1.3 with m = 64 MiB, t = 3, p = 1 derives the 32-byte AES-256-GCM key. The header line also serves as
 * AES-GCM associated data, so a file with another header never decrypts.
 */
internal object KeyFile {
    const val HEADER: String = "TELVY-ED25519-KEY-V1"
    const val SEED_BYTES: Int = 32

    /** A key file is a few hundred bytes; anything larger is not one. */
    const val MAX_FILE_BYTES: Long = 4096

    private const val SaltBytes = 16
    private const val FileLines = 4
    private const val NotAKeyFile = "not a Telvy update signing key file"
    private const val MemoryKiB = 64 * 1024
    private const val Iterations = 3
    private const val Parallelism = 1

    /** Returns the key file text; [seed] and [passphrase] are left to the caller to zero. */
    fun encode(seed: ByteArray, passphrase: CharArray): String {
        require(seed.size == SEED_BYTES) { "seed must be $SEED_BYTES bytes" }
        val salt = Crypto.randomBytes(SaltBytes)
        val key = deriveKey(passphrase, salt)
        try {
            val ciphertext = Crypto.aesGcmEncrypt(key, seed, HEADER.encodeToByteArray())
            return "$HEADER\n${Base64.encode(salt)}\n${Base64.encode(ciphertext)}\n"
        } finally {
            key.fill(0)
        }
    }

    /** Returns the 32-byte seed (caller zeroes it); a wrong passphrase or any tampering → [SignerException]. */
    fun decode(text: String, passphrase: CharArray): ByteArray {
        val lines = text.split('\n')
        if (lines.size != FileLines) failure(NotAKeyFile)
        val (header, saltText, ciphertextText) = lines
        if (header != HEADER || lines.last().isNotEmpty()) failure(NotAKeyFile)
        val salt = decodeBase64(saltText)
        val ciphertext = decodeBase64(ciphertextText)
        if (salt.size != SaltBytes) failure(NotAKeyFile)
        val key = deriveKey(passphrase, salt)
        val seed = try {
            Crypto.aesGcmDecrypt(key, ciphertext, HEADER.encodeToByteArray())
        } catch (e: CryptoException) {
            failure("wrong passphrase or corrupted key file", e)
        } finally {
            key.fill(0)
        }
        if (seed.size != SEED_BYTES) {
            seed.fill(0)
            failure(NotAKeyFile)
        }
        return seed
    }

    private fun decodeBase64(text: String): ByteArray = runCatching { Base64.decode(text) }.getOrNull()
        ?: failure(NotAKeyFile)

    private fun deriveKey(passphrase: CharArray, salt: ByteArray): ByteArray {
        val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withMemoryAsKB(MemoryKiB)
            .withIterations(Iterations)
            .withParallelism(Parallelism)
            .build()
        val password = utf8(passphrase)
        val key = ByteArray(Crypto.AES_KEY_BYTES)
        try {
            Argon2BytesGenerator().apply { init(parameters) }.generateBytes(password, key)
        } finally {
            password.fill(0)
            parameters.clear()
        }
        return key
    }

    /** UTF-8 bytes without an intermediate String; the encoder's buffer is zeroed too. */
    private fun utf8(chars: CharArray): ByteArray {
        val buffer = Charsets.UTF_8.newEncoder().encode(CharBuffer.wrap(chars))
        val bytes = ByteArray(buffer.remaining()).also(buffer::get)
        if (buffer.hasArray()) buffer.array().fill(0)
        return bytes
    }
}

/** RFC 8032 Ed25519 with a 32-byte seed (BouncyCastle). */
internal object Ed25519Keys {
    fun publicKey(seed: ByteArray): ByteArray =
        ByteArray(Ed25519.PUBLIC_KEY_SIZE).also { Ed25519.generatePublicKey(seed, 0, it, 0) }

    fun sign(seed: ByteArray, publicKey: ByteArray, message: ByteArray): ByteArray =
        ByteArray(Ed25519.SIGNATURE_SIZE).also { Ed25519.sign(seed, 0, publicKey, 0, message, 0, message.size, it, 0) }

    /** SHA-256 (lowercase hex) of the raw 32-byte public key. */
    fun fingerprint(publicKey: ByteArray): String = Crypto.sha256(publicKey).toHex()
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
