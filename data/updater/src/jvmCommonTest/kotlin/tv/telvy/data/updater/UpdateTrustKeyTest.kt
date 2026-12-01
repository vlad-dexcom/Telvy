package tv.telvy.data.updater

import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals

/** packaging §3.5: the embedded update key is exactly the owner's release key (fingerprint from the paper record). */
class UpdateTrustKeyTest {
    @Test
    fun packagingEmbeddedReleaseKeyFingerprint() {
        val keys = decodePublicKeys(UpdateTrust.PUBLIC_KEYS)
        assertEquals(1, keys.size)
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(keys.single())
            .joinToString("") { "%02x".format(it) }
        assertEquals("f41840f93e82ee46b79123ca1993e3250cacbeb20036f4018b015477d3f0c9e7", fingerprint)
    }
}
