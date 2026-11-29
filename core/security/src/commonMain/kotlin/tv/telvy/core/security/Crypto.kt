package tv.telvy.core.security

/** Cryptographic primitives (JVM providers + BouncyCastle on both platforms). */
public object Crypto {
    public const val AES_KEY_BYTES: Int = 32

    /** SecureRandom bytes. */
    public fun randomBytes(size: Int): ByteArray = platformRandomBytes(size)

    /** Returns version(1) || iv(12) || ciphertext+tag(16). Fresh random IV per call. */
    public fun aesGcmEncrypt(key: ByteArray, plaintext: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray =
        platformAesGcmEncrypt(key, plaintext, aad)

    /** Throws CryptoException on wrong key, tampered data, wrong AAD or malformed input. */
    public fun aesGcmDecrypt(key: ByteArray, data: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray =
        platformAesGcmDecrypt(key, data, aad)

    /** RFC 8032 Ed25519; returns false (never throws) for bad lengths, non-canonical or invalid signatures. */
    public fun ed25519Verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean =
        platformEd25519Verify(publicKey, message, signature)

    public fun sha256(data: ByteArray): ByteArray = platformSha256(data)

    /**
     * Argon2id (RFC 9106) via BouncyCastle `Argon2BytesGenerator`, version 0x13. [params] must satisfy
     * [Argon2Params.isAllowed]; throws CryptoException otherwise, without deriving. The caller owns [password] and
     * zeroes it afterwards; the UTF-8 copy made here is zeroed after derivation.
     */
    @Suppress("ThrowsCount") // One rejection per invalid input, before any derivation.
    public fun argon2id(
        password: CharArray,
        salt: ByteArray,
        params: Argon2Params,
        outputBytes: Int = AES_KEY_BYTES,
    ): ByteArray {
        if (!Argon2Params.isAllowed(params)) throw CryptoException("Argon2 parameters out of bounds")
        if (salt.size < MIN_SALT_BYTES) throw CryptoException("Argon2 salt too short")
        if (outputBytes !in MIN_OUTPUT_BYTES..MAX_OUTPUT_BYTES) throw CryptoException("Argon2 output length invalid")
        val encoded = encodeUtf8(password)
        return try {
            argon2idRaw(encoded, salt, params, outputBytes)
        } finally {
            encoded.fill(0)
        }
    }

    private const val MIN_SALT_BYTES = 8
    private const val MIN_OUTPUT_BYTES = 4
    private const val MAX_OUTPUT_BYTES = 64
}

/** Argon2id cost parameters (settings-feature §3.2). */
public data class Argon2Params(val memoryKiB: Int, val iterations: Int, val parallelism: Int) {
    public companion object {
        /** Used for every new export: 19 MiB, t = 2, p = 1 (OWASP minimum; fits low-RAM TV devices). */
        public val DEFAULT: Argon2Params = Argon2Params(memoryKiB = 19_456, iterations = 2, parallelism = 1)

        private val AllowedMemoryKiB = 19_456..65_536
        private val AllowedIterations = 2..4

        /** Bounds accepted on import (DoS guard): memory 19 456..65 536 KiB, iterations 2..4, parallelism 1. */
        public fun isAllowed(params: Argon2Params): Boolean =
            params.memoryKiB in AllowedMemoryKiB && params.iterations in AllowedIterations && params.parallelism == 1
    }
}

/**
 * Argon2id with every RFC 9106 input (no bounds check; for [Crypto.argon2id] and the RFC test vector). [secret] and
 * [associatedData] are the optional K and X inputs.
 */
@Suppress("LongParameterList") // The RFC 9106 inputs.
internal fun argon2idRaw(
    password: ByteArray,
    salt: ByteArray,
    params: Argon2Params,
    outputBytes: Int,
    secret: ByteArray = ByteArray(0),
    associatedData: ByteArray = ByteArray(0),
): ByteArray = platformArgon2id(password, salt, params, outputBytes, secret, associatedData)

/** UTF-8 of [chars] without an intermediate String; unpaired surrogates become '?'. */
@Suppress("MagicNumber") // UTF-8 bit layout.
internal fun encodeUtf8(chars: CharArray): ByteArray {
    val out = ByteArray(chars.size * 3)
    var n = 0
    var i = 0
    while (i < chars.size) {
        val c = chars[i].code
        when {
            c < 0x80 -> out[n++] = c.toByte()
            c < 0x800 -> {
                out[n++] = (0xC0 or (c shr 6)).toByte()
                out[n++] = (0x80 or (c and 0x3F)).toByte()
            }
            c in 0xD800..0xDBFF && i + 1 < chars.size && chars[i + 1].code in 0xDC00..0xDFFF -> {
                val cp = 0x10000 + ((c - 0xD800) shl 10) + (chars[++i].code - 0xDC00)
                out[n++] = (0xF0 or (cp shr 18)).toByte()
                out[n++] = (0x80 or ((cp shr 12) and 0x3F)).toByte()
                out[n++] = (0x80 or ((cp shr 6) and 0x3F)).toByte()
                out[n++] = (0x80 or (cp and 0x3F)).toByte()
            }
            c in 0xD800..0xDFFF -> out[n++] = '?'.code.toByte()
            else -> {
                out[n++] = (0xE0 or (c shr 12)).toByte()
                out[n++] = (0x80 or ((c shr 6) and 0x3F)).toByte()
                out[n++] = (0x80 or (c and 0x3F)).toByte()
            }
        }
        i++
    }
    return out.copyOf(n).also { out.fill(0) }
}

public class CryptoException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal expect fun platformRandomBytes(size: Int): ByteArray

internal expect fun platformAesGcmEncrypt(key: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray

internal expect fun platformAesGcmDecrypt(key: ByteArray, data: ByteArray, aad: ByteArray): ByteArray

internal expect fun platformEd25519Verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean

internal expect fun platformSha256(data: ByteArray): ByteArray

@Suppress("LongParameterList") // The RFC 9106 inputs.
internal expect fun platformArgon2id(
    password: ByteArray,
    salt: ByteArray,
    params: Argon2Params,
    outputBytes: Int,
    secret: ByteArray,
    associatedData: ByteArray,
): ByteArray
