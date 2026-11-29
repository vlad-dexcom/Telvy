package tv.telvy.data.youtube.newpipe

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.runBlocking
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import tv.telvy.core.common.AppError
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.network.CleartextRequestException
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KtorDownloaderTest : LogCheckingTest() {
    private val requests = mutableListOf<HttpRequestData>()

    private fun downloader(
        maxBytes: Long = 1_000,
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { respond("ok") },
    ): KtorDownloader {
        val engine = MockEngine { request ->
            requests += request
            handler(request)
        }
        return KtorDownloader(createHttpClient(engine, NetworkConfig(userAgent = "TelvyDefault/1")), maxBytes)
    }

    private fun bodyOf(request: HttpRequestData): String? =
        (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString()

    @Test
    fun ac26ForwardsMethodHeadersAndBodyAndMapsTheResponse() {
        val downloader = downloader { request ->
            if (request.url.encodedPath == "/redirect") {
                respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://www.youtube.com/final"))
            } else {
                respond("""{"ok":true}""", HttpStatusCode.Created, headersOf("X-Test", listOf("a", "b")))
            }
        }
        val post = Request.newBuilder()
            .post("https://www.youtube.com/youtubei/v1/player?prettyPrint=false", """{"videoId":"x"}""".toByteArray())
            .setHeader("Content-Type", "application/json")
            .setHeader("X-YouTube-Client-Name", "5")
            .setHeader("User-Agent", "com.google.visionos.youtube/1.0")
            .build()
        val response = downloader.execute(post)
        val sent = requests.single()
        assertEquals("POST", sent.method.value)
        assertEquals("5", sent.headers["X-YouTube-Client-Name"])
        assertEquals(listOf("com.google.visionos.youtube/1.0"), sent.headers.getAll(HttpHeaders.UserAgent))
        assertEquals("application/json", sent.body.contentType.toString())
        assertEquals("""{"videoId":"x"}""", bodyOf(sent))
        assertEquals(201, response.responseCode())
        assertEquals("""{"ok":true}""", response.responseBody())
        assertEquals(listOf("a", "b"), response.responseHeaders()["X-Test"])
        val redirected = downloader.execute(Request.newBuilder().get("https://www.youtube.com/redirect").build())
        assertEquals("https://www.youtube.com/final", redirected.latestUrl())
        assertEquals(listOf(BROWSER_USER_AGENT), requests.last().headers.getAll(HttpHeaders.UserAgent))
    }

    /** Regression: with the app's `Telvy/<version>` agent, YouTube entity-escaped Cyrillic search suggestions. */
    @Test
    fun ac26RequestsWithoutANewPipeAgentSendABrowserAgentNotTheClientDefault() {
        val downloader = downloader()
        downloader.execute(
            Request.newBuilder()
                .get("https://suggestqueries-clients6.youtube.com/complete/search?client=youtube&q=%D0%BA%D0%BE%D1%82")
                .build(),
        )
        val agents = requests.single().headers.getAll(HttpHeaders.UserAgent).orEmpty()
        assertEquals(listOf(BROWSER_USER_AGENT), agents)
        assertTrue(agents.single().startsWith("Mozilla/5.0"))
    }

    @Test
    fun ac26Http429IsABotCheck() {
        val downloader = downloader { respond("", HttpStatusCode.TooManyRequests) }
        val error = assertFailsWith<ReCaptchaException> {
            downloader.execute(Request.newBuilder().get("https://www.youtube.com/results?search_query=x").build())
        }
        assertEquals(UnavailableReason.BotCheck, (ErrorMapper.map(error) as AppError.Unavailable).reason)
    }

    @Test
    fun ac27HostsOutsideTheAllowListAndCleartextNeverReachTheEngine() {
        val downloader = downloader { request ->
            if (request.url.host == "www.youtube.com") {
                respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://evil.example/steal"))
            } else {
                respond("ok")
            }
        }
        listOf(
            "https://evil.example/",
            "https://www.google.com/search",
            "https://accounts.google.com/",
            "https://youtube.com.evil.example/",
            "https://notyoutube.com/",
            "https://googlevideo.evil/",
        ).forEach { url ->
            assertFailsWith<HostNotAllowedException>(url) { downloader.execute(Request.newBuilder().get(url).build()) }
        }
        assertFailsWith<CleartextRequestException> {
            downloader.execute(Request.newBuilder().get("http://www.youtube.com/").build())
        }
        assertTrue(requests.isEmpty())
        // A redirect to a foreign host is rejected before it is sent, at once (never retried).
        val started = System.nanoTime()
        assertFailsWith<HostNotAllowedException> {
            downloader.execute(Request.newBuilder().get("https://www.youtube.com/watch").build())
        }
        assertTrue(System.nanoTime() - started < 1_000_000_000L, "blocked redirect was retried")
        assertEquals(3, logs.entries.count { "evil.example" in it.message }, "two direct + one redirect, once each")
        assertEquals(listOf("www.youtube.com"), requests.map { it.url.host })
        listOf(
            "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com",
            "suggestqueries-clients6.youtube.com",
            "youtube-nocookie.com", "www.youtube-nocookie.com", "youtubei.googleapis.com", "rr1---sn-x.googlevideo.com",
        ).forEach { assertTrue(HostAllowList.isAllowed(it), it) }
        listOf("google.com", "www.google.com", "consent.google.com", "googleapis.com", "evil.com", "")
            .forEach { assertFalse(HostAllowList.isAllowed(it), it) }
        assertTrue(logs.entries.any { "evil.example" in it.message && "/steal" !in it.message })
    }

    @Test
    fun ac28OversizedBodiesAreAborted() {
        val declared = downloader(maxBytes = 100) { respond("x".repeat(101)) }
        assertFailsWith<ResponseTooLargeException> {
            declared.execute(Request.newBuilder().get("https://www.youtube.com/a").build())
        }
        val streamed = downloader(maxBytes = 100) {
            respond(ByteReadChannel("y".repeat(10_000).toByteArray()), HttpStatusCode.OK)
        }
        assertFailsWith<ResponseTooLargeException> {
            streamed.execute(Request.newBuilder().get("https://www.youtube.com/b").build())
        }
        val fits = downloader(maxBytes = 100) { respond("z".repeat(100)) }
        assertEquals(
            100,
            fits.execute(Request.newBuilder().get("https://www.youtube.com/c").build()).responseBody().length
        )
    }

    @Test
    fun ac29NoAuthorizationAndNoCookieJar() = runBlocking {
        val downloader = downloader { request ->
            if (request.url.encodedPath == "/login") {
                respond("", HttpStatusCode.OK, headersOf(HttpHeaders.SetCookie, "SID=secret; Domain=.youtube.com"))
            } else {
                respond("ok")
            }
        }
        downloader.execute(
            Request.newBuilder().get("https://www.youtube.com/login").setHeader("Authorization", "Bearer x").build(),
        )
        downloader.execute(Request.newBuilder().get("https://www.youtube.com/next").build())
        downloader.execute(
            Request.newBuilder().get("https://www.youtube.com/consent").setHeader("Cookie", "SOCS=CAE=").build()
        )
        assertTrue(requests.none { it.headers.contains(HttpHeaders.Authorization) })
        assertNull(requests[1].headers[HttpHeaders.Cookie])
        assertEquals("SOCS=CAE=", requests[2].headers[HttpHeaders.Cookie])
    }
}
