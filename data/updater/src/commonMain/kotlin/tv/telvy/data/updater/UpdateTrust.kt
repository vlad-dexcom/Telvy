package tv.telvy.data.updater

import kotlin.io.encoding.Base64

public object UpdateTrust {
    /** Domain-separation prefix: the signed message is DOMAIN.encodeToByteArray() + manifestBytes. */
    public const val DOMAIN: String = "telvy-update-manifest-v1\n"

    /**
     * Base64 (standard) 32-byte Ed25519 public keys; at most 2 (rotation, §7 decision 5). With no key the updater is
     * NotConfigured and never connects. packaging §3.5: the release key, SHA-256 fingerprint of the raw key
     * `f41840f93e82ee46b79123ca1993e3250cacbeb20036f4018b015477d3f0c9e7` (compare with the owner's paper record).
     */
    public val PUBLIC_KEYS: List<String> = listOf("2X1FP7RTgq6AVDNr6Xjb0ZCRYH01hmj2kHhKTom9vmg=")

    internal const val MAX_KEYS: Int = 2
    internal const val PUBLIC_KEY_BYTES: Int = 32
}

/** Decodes embedded keys; throws IllegalArgumentException for a malformed key or more than [UpdateTrust.MAX_KEYS]. */
internal fun decodePublicKeys(keys: List<String>): List<ByteArray> {
    require(keys.size <= UpdateTrust.MAX_KEYS) { "At most ${UpdateTrust.MAX_KEYS} update keys may be embedded" }
    return keys.map { text ->
        val bytes = runCatching { Base64.Default.decode(text) }.getOrNull()
        require(bytes != null && bytes.size == UpdateTrust.PUBLIC_KEY_BYTES && Base64.Default.encode(bytes) == text) {
            "Embedded update key is not Base64 of ${UpdateTrust.PUBLIC_KEY_BYTES} bytes"
        }
        bytes
    }
}
