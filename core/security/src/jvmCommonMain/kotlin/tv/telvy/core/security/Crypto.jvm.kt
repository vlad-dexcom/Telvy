package tv.telvy.core.security

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.math.ec.rfc8032.Ed25519
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private const val FormatVersion: Byte = 1
private const val IvBytes = 12
private const val TagBits = 128
private const val TagBytes = TagBits / 8
private const val Transformation = "AES/GCM/NoPadding"

private val secureRandom = SecureRandom()

internal actual fun platformRandomBytes(size: Int): ByteArray {
    require(size >= 0) { "size must be non-negative" }
    return ByteArray(size).also(secureRandom::nextBytes)
}

internal actual fun platformAesGcmEncrypt(key: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray {
    val keySpec = aesKey(key)
    val iv = platformRandomBytes(IvBytes)
    val ciphertext = try {
        Cipher.getInstance(Transformation).run {
            init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(TagBits, iv))
            updateAAD(aad)
            doFinal(plaintext)
        }
    } catch (e: GeneralSecurityException) {
        throw CryptoException("AES-GCM encryption failed", e)
    }
    return byteArrayOf(FormatVersion) + iv + ciphertext
}

internal actual fun platformAesGcmDecrypt(key: ByteArray, data: ByteArray, aad: ByteArray): ByteArray {
    val keySpec = aesKey(key)
    requireWellFormed(data)
    return try {
        Cipher.getInstance(Transformation).run {
            init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(TagBits, data, 1, IvBytes))
            updateAAD(aad)
            doFinal(data, 1 + IvBytes, data.size - 1 - IvBytes)
        }
    } catch (e: GeneralSecurityException) {
        throw CryptoException("AES-GCM decryption failed", e)
    }
}

private fun requireWellFormed(data: ByteArray) {
    when {
        data.size < 1 + IvBytes + TagBytes -> throw CryptoException("Ciphertext is too short")
        data[0] != FormatVersion -> throw CryptoException("Unsupported ciphertext version")
    }
}

private fun aesKey(key: ByteArray): SecretKeySpec {
    if (key.size != Crypto.AES_KEY_BYTES) throw CryptoException("AES key must be ${Crypto.AES_KEY_BYTES} bytes")
    return SecretKeySpec(key, "AES")
}

@Suppress("TooGenericExceptionCaught", "SwallowedException")
internal actual fun platformEd25519Verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
    if (publicKey.size != Ed25519.PUBLIC_KEY_SIZE || signature.size != Ed25519.SIGNATURE_SIZE) return false
    // BouncyCastle rejects non-canonical S (S >= L) and invalid points by returning false.
    return try {
        Ed25519.verify(signature, 0, publicKey, 0, message, 0, message.size)
    } catch (e: RuntimeException) {
        false
    }
}

internal actual fun platformSha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

@Suppress("LongParameterList")
internal actual fun platformArgon2id(
    password: ByteArray,
    salt: ByteArray,
    params: Argon2Params,
    outputBytes: Int,
    secret: ByteArray,
    associatedData: ByteArray,
): ByteArray {
    val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
        .withVersion(Argon2Parameters.ARGON2_VERSION_13)
        .withSalt(salt)
        .withSecret(secret)
        .withAdditional(associatedData)
        .withMemoryAsKB(params.memoryKiB)
        .withIterations(params.iterations)
        .withParallelism(params.parallelism)
        .build()
    val generator = Argon2BytesGenerator()
    generator.init(parameters)
    return ByteArray(outputBytes).also { generator.generateBytes(password, it) }
}
