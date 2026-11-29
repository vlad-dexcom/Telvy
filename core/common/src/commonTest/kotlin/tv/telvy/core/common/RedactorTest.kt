package tv.telvy.core.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RedactorTest {
    private fun assertRedacted(input: String, vararg secrets: String) {
        val output = Redactor.redact(input)
        secrets.forEach { assertFalse(it in output, "'$it' leaked in: $output") }
        assertTrue(Redactor.MASK in output, output)
    }

    @Test
    fun ac4_masksAuthorizationHeader() {
        assertEquals("Authorization: [REDACTED]", Redactor.redact("Authorization: Bearer x"))
        assertRedacted("-> authorization: Bearer ya29.a0AfH6SM", "ya29")
        assertRedacted("Proxy-Authorization: Basic dXNlcjpwYXNz", "dXNlcjpwYXNz")
    }

    @Test
    fun ac4_masksCookieHeaders() {
        assertRedacted("Cookie: SID=abc123; HSID=def456", "abc123", "def456")
        assertRedacted("<- Set-Cookie: __Secure-3PSID=topsecret; Path=/", "topsecret")
        assertRedacted("X-Goog-Visitor-Id: CgtVisitor", "CgtVisitor")
    }

    @Test
    fun ac4_masksSensitiveQueryParams() {
        listOf("access_token", "refresh_token", "sig", "signature", "pot", "key", "lsig", "id_token", "code")
            .forEach { name -> assertRedacted("https://h.example/p?a=1&$name=SECRET123&b=2", "SECRET123") }
        assertEquals(
            "https://h.example/p?access_token=[REDACTED]&v=1",
            Redactor.redact("https://h.example/p?access_token=abc&v=1"),
        )
    }

    @Test
    fun ac4_masksJsonFields() {
        assertEquals(
            """{"access_token":"[REDACTED]","expires_in":3599}""",
            Redactor.redact("""{"access_token":"ya29.abc","expires_in":3599}"""),
        )
        assertRedacted("""{ "refresh_token" : "1//0gAbc\"def" }""", "0gAbc", "def")
        assertRedacted("""{"device_code": 12345}""", "12345")
    }

    @Test
    fun ac4_masksFormBodyClientSecret() {
        assertEquals(
            "client_id=abc.apps&client_secret=[REDACTED]&grant_type=x",
            Redactor.redact("client_id=abc.apps&client_secret=SECRETVALUE&grant_type=x"),
        )
    }

    @Test
    fun ac4_masksBearerTokenAnywhere() {
        assertEquals("token was Bearer [REDACTED] here", Redactor.redact("token was Bearer abc.def-ghi here"))
    }

    @Test
    fun ac4_leavesNonSensitiveTextUnchanged() {
        listOf(
            "?v=dQw4w9WgXcQ&t=10",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=10",
            "monkey=banana&api_key_hint=1&keyboard=us",
            "Author: someone, authority granted",
            "Content-Type: application/json",
            "",
        ).forEach { assertEquals(it, Redactor.redact(it)) }
    }

    @Test
    fun isSensitiveHeaderIsCaseInsensitive() {
        listOf("Authorization", "proxy-authorization", "COOKIE", "Set-Cookie", "x-goog-visitor-id")
            .forEach { assertTrue(Redactor.isSensitiveHeader(it), it) }
        listOf("Accept", "User-Agent", "Content-Type").forEach { assertFalse(Redactor.isSensitiveHeader(it), it) }
    }
}
