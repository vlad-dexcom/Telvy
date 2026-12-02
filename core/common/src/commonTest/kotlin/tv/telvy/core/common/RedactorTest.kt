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
    fun ac4MasksAuthorizationHeader() {
        assertEquals("Authorization: [REDACTED]", Redactor.redact("Authorization: Bearer x"))
        assertRedacted("-> authorization: Bearer ya29.a0AfH6SM", "ya29")
        assertRedacted("Proxy-Authorization: Basic dXNlcjpwYXNz", "dXNlcjpwYXNz")
    }

    @Test
    fun ac4MasksCookieHeaders() {
        assertRedacted("Cookie: SID=abc123; HSID=def456", "abc123", "def456")
        assertRedacted("<- Set-Cookie: __Secure-3PSID=topsecret; Path=/", "topsecret")
        assertRedacted("X-Goog-Visitor-Id: CgtVisitor", "CgtVisitor")
    }

    @Test
    fun ac4MasksSensitiveQueryParams() {
        listOf("access_token", "refresh_token", "sig", "signature", "pot", "key", "lsig", "id_token", "code")
            .forEach { name -> assertRedacted("https://h.example/p?a=1&$name=SECRET123&b=2", "SECRET123") }
        assertEquals(
            "https://h.example/p?access_token=[REDACTED]&v=1",
            Redactor.redact("https://h.example/p?access_token=abc&v=1"),
        )
    }

    @Test
    fun ac4MasksJsonFields() {
        assertEquals(
            """{"access_token":"[REDACTED]","expires_in":3599}""",
            Redactor.redact("""{"access_token":"ya29.abc","expires_in":3599}"""),
        )
        assertRedacted("""{ "refresh_token" : "1//0gAbc\"def" }""", "0gAbc", "def")
        assertRedacted("""{"device_code": 12345}""", "12345")
    }

    @Test
    fun ac4MasksFormBodyClientSecret() {
        assertEquals(
            "client_id=abc.apps&client_secret=[REDACTED]&grant_type=x",
            Redactor.redact("client_id=abc.apps&client_secret=SECRETVALUE&grant_type=x"),
        )
    }

    @Test
    fun ac4MasksBearerTokenAnywhere() {
        assertEquals("token was Bearer [REDACTED] here", Redactor.redact("token was Bearer abc.def-ghi here"))
    }

    @Test
    fun ac4MasksJsonEscapedAmpersandSeparators() {
        // How InnerTube JSON escapes '&' inside stream URLs (seen in kotlinx.serialization error excerpts).
        val input = "\"url\":\"https://rr1.googlevideo.com/videoplayback?expire=1\\u0026sig=SIGSECRET\\u0026" +
            "pot=POTSECRET\\u0026itag=22\""
        val output = Redactor.redact(input)
        assertRedacted(input, "SIGSECRET", "POTSECRET")
        assertTrue("itag=22" in output, output)
        assertTrue("expire=1" in output, output)
    }

    @Test
    fun ac4MasksUrlEncodedNestedParams() {
        assertRedacted("https://a.example/r?next=https%3A%2F%2Fb%3Fv%3D1%26sig%3DSIGSECRET%26x%3D2", "SIGSECRET")
        assertRedacted("continue=%3Faccess_token%3DTOKSECRET", "TOKSECRET")
        assertRedacted("u=x%26access_token%3DTOKSECRET%26v%3D1", "TOKSECRET")
        assertTrue("%26v%3D1" in Redactor.redact("u=x%26access_token%3DTOKSECRET%26v%3D1"))
    }

    @Test
    fun ac4MasksTruncatedJson() {
        assertRedacted("""{"access_token":"ya29.TOKSECRET""", "TOKSECRET")
        assertRedacted("""Unexpected JSON token at offset 9: {"refresh_token": "1//REFRESHSECRET""", "REFRESHSECRET")
    }

    @Test
    fun ac4MasksEscapedNestedJson() {
        assertRedacted("""{"body":"{\"refresh_token\":\"1//REFRESHSECRET\",\"x\":1}"}""", "REFRESHSECRET")
        assertRedacted("""{\"access_token\": \"TOKSECRET""", "TOKSECRET")
    }

    @Test
    fun ac4MasksQuotedHeaderKeys() {
        assertRedacted("""{"Cookie": "SID=COOKIESECRET; HSID=x"}""", "COOKIESECRET")
        assertRedacted("""{"authorization":"Bearer AUTHSECRET","accept":"*/*"}""", "AUTHSECRET")
        assertRedacted("""headers={"Set-Cookie": "a=SETSECRET"}""", "SETSECRET")
    }

    /** updater AC-36: signed GitHub release-asset redirect URLs. */
    @Test
    fun updaterAc36MasksSignedAssetUrlParams() {
        assertRedacted(
            "https://objects.githubusercontent.com/a?X-Amz-Algorithm=AWS4&X-Amz-Credential=cred123" +
                "&X-Amz-Signature=sig456&jwt=jwt789&token=tok000&sig=s1",
            "cred123",
            "sig456",
            "jwt789",
            "tok000",
            "s1",
        )
        assertRedacted("x-amz-signature=lower1", "lower1")
        assertEquals("tokens=1&my_token=2", Redactor.redact("tokens=1&my_token=2"))
    }

    @Test
    fun ac4LeavesNonSensitiveTextUnchanged() {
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

    /** remote-control AC-62: Lounge/DIAL identifiers in query strings, form bodies and JSON. */
    @Test
    fun remoteControlAc62MasksLoungeParams() {
        listOf(
            "screen_id", "screenId", "screen_ids", "lounge_token", "loungeToken", "loungeIdToken", "pairing_code",
            "pairingCode", "SID", "gsessionid", "AID", "ctt", "device_id",
        ).forEach { name ->
            assertRedacted("https://www.youtube.com/api/lounge/bc/bind?RID=1&$name=SECRET9&v=2", "SECRET9")
            assertRedacted("$name=SECRET9&theme=cl", "SECRET9")
            assertRedacted("""{"$name":"SECRET9"}""", "SECRET9")
        }
        assertEquals("theme=cl&said=1", Redactor.redact("theme=cl&said=1"))
    }

    /** remote-sender AC-S28: the sender's stored per-screen device ID is masked too. */
    @Test
    fun senderAcS28MasksTheSenderDeviceId() {
        assertRedacted("""{"localId":"x","deviceId":"SECRET9"}""", "SECRET9")
        assertRedacted("deviceId=SECRET9&v=2", "SECRET9")
    }
}
