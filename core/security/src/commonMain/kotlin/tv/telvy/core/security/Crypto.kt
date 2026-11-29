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
}

public class CryptoException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal expect fun platformRandomBytes(size: Int): ByteArray

internal expect fun platformAesGcmEncrypt(key: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray

internal expect fun platformAesGcmDecrypt(key: ByteArray, data: ByteArray, aad: ByteArray): ByteArray

internal expect fun platformEd25519Verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean

internal expect fun platformSha256(data: ByteArray): ByteArray
