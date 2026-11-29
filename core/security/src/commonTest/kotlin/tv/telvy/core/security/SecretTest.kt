package tv.telvy.core.security

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class SecretTest {
    private data class Holder(val name: String, val token: Secret)

    @Test
    fun ac21_secretNeverRendersItsValue() {
        val secret = Secret("ya29.super-secret")
        assertEquals("[REDACTED]", secret.toString())
        assertEquals("token=[REDACTED]", "token=$secret")
        assertFalse("super-secret" in Holder("a", secret).toString())
        assertEquals("ya29.super-secret", secret.value)
    }
}
