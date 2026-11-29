@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.data.auth

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppError
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.core.security.Secret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

private class FakeTokens : AccessTokenProvider {
    val tokens = mutableMapOf<String, TokenResult>("acct-1" to token("tok-1"), "acct-2" to token("tok-2"))
    var renewed: TokenResult = token("tok-renewed")
    val rejections = mutableListOf<Pair<String, String>>()

    override suspend fun accessToken(accountId: String): TokenResult = tokens[accountId] ?: TokenResult.NotSignedIn

    override suspend fun refreshAfterRejection(accountId: String, rejected: Secret): TokenResult {
        rejections += accountId to rejected.value
        return renewed
    }

    companion object {
        fun token(value: String) = TokenResult.Token(Secret(value), Instant.fromEpochMilliseconds(Long.MAX_VALUE / 2))
    }
}

class GoogleAuthTest {
    private val config = NetworkConfig(userAgent = "Telvy/test")
    private val tokens = FakeTokens()
    private var defaultAccount: String? = "acct-1"
    private var respond: (HttpRequestData) -> HttpStatusCode = { HttpStatusCode.OK }
    private var redirect: (HttpRequestData) -> String? = { null }
    private val engine = MockEngine { request -> handle(request) }
    private val client: HttpClient = createGoogleApiClient(engine, config, tokens) { defaultAccount }

    private fun MockRequestHandleScope.handle(request: HttpRequestData): HttpResponseData {
        redirect(request)?.let { return respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, it)) }
        return respond("ok", respond(request))
    }

    private fun authOf(index: Int): String? = engine.requestHistory[index].headers[HttpHeaders.Authorization]

    @Test
    fun ac26AllowList() {
        listOf(
            "https://www.youtube.com",
            "https://m.youtube.com/watch",
            "https://youtubei.googleapis.com/youtubei/v1/browse",
            "https://oauth2.googleapis.com/token",
            "https://WWW.YOUTUBE.COM./",
            "https://www.youtube.com:443/",
        ).forEach { assertTrue(GoogleAuthHosts.isAllowed(Url(it)), it) }
        listOf(
            "http://www.youtube.com",
            "https://youtube.com.evil.com",
            "https://evilyoutube.com",
            "https://youtube.com",
            "https://googleapis.com",
            "https://www.youtube.com:8443",
            "https://sponsor.ajay.app",
            "https://www.youtube.com@evil.com",
            "https://user:pass@www.youtube.com/",
            "https://142.250.74.46/",
            "https://[2a00:1450:4001::200e]/",
            "https://www.youtube.com.evil.com./",
            "https://.youtube.com/",
            "wss://www.youtube.com/",
        ).forEach { assertFalse(GoogleAuthHosts.isAllowed(Url(it)), it) }
    }

    @Test
    fun ac27HeaderOnlyForAllowedHostsAndManualHeadersStripped() = runTest {
        client.get("https://www.youtube.com/youtubei/v1/browse")
        client.get("https://sponsor.ajay.app/api/skipSegments") { header(HttpHeaders.Authorization, "Bearer stolen") }
        client.get("https://www.youtube.com/x") { header(HttpHeaders.Authorization, "Bearer manual") }
        assertEquals("Bearer tok-1", authOf(0))
        assertNull(authOf(1))
        assertEquals("Bearer tok-1", authOf(2))
    }

    @Test
    fun ac28RedirectToForeignHostDropsHeader() = runTest {
        redirect = { if (it.url.host == "www.youtube.com") "https://evil.example.com/collect" else null }
        client.get("https://www.youtube.com/start")
        assertEquals(listOf("www.youtube.com", "evil.example.com"), engine.requestHistory.map { it.url.host })
        assertEquals("Bearer tok-1", authOf(0))
        assertNull(authOf(1))
    }

    @Test
    fun ac28RedirectBetweenAllowedHostsKeepsHeader() = runTest {
        redirect = { if (it.url.host == "www.youtube.com") "https://m.youtube.com/next" else null }
        client.get("https://www.youtube.com/start")
        assertEquals("Bearer tok-1", authOf(1))
    }

    @Test
    fun ac29Attributes() = runTest {
        client.get("https://www.youtube.com/a") { attributes.put(NoAuth, Unit) }
        client.get("https://www.youtube.com/b") { attributes.put(AuthAccountKey, "acct-2") }
        client.get("https://www.youtube.com/c") { attributes.put(ExplicitBearer, Secret("explicit")) }
        client.get("https://evil.example.com/d") { attributes.put(ExplicitBearer, Secret("explicit")) }
        client.get("https://www.youtube.com/e") { attributes.put(AuthAccountKey, "unknown") }
        defaultAccount = null
        client.get("https://www.youtube.com/f")
        assertEquals(listOf(null, "Bearer tok-2", "Bearer explicit", null, null, null), (0..5).map(::authOf))
    }

    @Test
    fun ac29ExplicitBearerIsNotRetriedOn401() = runTest {
        respond = { HttpStatusCode.Unauthorized }
        val response = client.get("https://www.youtube.com/c") { attributes.put(ExplicitBearer, Secret("explicit")) }
        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertEquals(1, engine.requestHistory.size)
        assertTrue(tokens.rejections.isEmpty())
    }

    @Test
    fun ac30OneRefreshAndOneRetryOn401() = runTest {
        respond = {
            val stale = it.headers[HttpHeaders.Authorization] == "Bearer tok-1"
            if (stale) HttpStatusCode.Unauthorized else HttpStatusCode.OK
        }
        assertEquals(HttpStatusCode.OK, client.get("https://www.youtube.com/feed").status)
        assertEquals(listOf("acct-1" to "tok-1"), tokens.rejections)
        assertEquals(listOf("Bearer tok-1", "Bearer tok-renewed"), (0..1).map(::authOf))
    }

    @Test
    fun ac30SecondUnauthorizedIsReturnedWithoutLoop() = runTest {
        respond = { HttpStatusCode.Unauthorized }
        assertEquals(HttpStatusCode.Unauthorized, client.get("https://www.youtube.com/feed").status)
        assertEquals(2, engine.requestHistory.size)
        assertEquals(1, tokens.rejections.size)
    }

    @Test
    fun ac30ReauthRequiredReturnsOriginal401() = runTest {
        respond = { HttpStatusCode.Unauthorized }
        tokens.renewed = TokenResult.ReauthRequired
        assertEquals(HttpStatusCode.Unauthorized, client.get("https://www.youtube.com/feed").status)
        assertEquals(1, engine.requestHistory.size)

        tokens.renewed = TokenResult.Failure(AppError.Network("offline"))
        assertEquals(HttpStatusCode.Unauthorized, client.get("https://www.youtube.com/feed").status)
        assertEquals(2, engine.requestHistory.size)
    }

    @Test
    fun ac30UnauthorizedFromForeignHostIsNotRefreshed() = runTest {
        respond = { HttpStatusCode.Unauthorized }
        client.get("https://sponsor.ajay.app/x")
        assertTrue(tokens.rejections.isEmpty())
    }

    @Test
    fun ac31ThirdPartyClientNeverCarriesAuthorization() = runTest {
        val plainEngine = MockEngine { respond("ok") }
        val plain = createHttpClient(plainEngine, config)
        client.get("https://www.youtube.com/a")
        plain.get("https://www.youtube.com/a")
        plain.get("https://sponsor.ajay.app/api/skipSegments")
        assertEquals("Bearer tok-1", authOf(0))
        assertTrue(plainEngine.requestHistory.all { it.headers[HttpHeaders.Authorization] == null })
        assertEquals(2, plainEngine.requestHistory.size)
    }
}
