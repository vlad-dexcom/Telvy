package tv.telvy.core.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.testing.RecordingLogSink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class HttpClientFactoryTest {
    private val config = NetworkConfig(userAgent = "Telvy/test")

    private fun client(config: NetworkConfig = this.config, handler: MockRequestHandler): Pair<HttpClient, MockEngine> {
        val engine = MockEngine(handler)
        return createHttpClient(engine, config, RetryDelay.None) {} to engine
    }

    @Test
    fun ac6CleartextRequestFailsBeforeReachingEngine() = runTest {
        val (client, engine) = client { respond("ok") }
        assertFailsWith<CleartextRequestException> { client.get("http://www.youtube.com/") }
        assertFailsWith<CleartextRequestException> { client.post("http://example.com/x") }
        assertTrue(engine.requestHistory.isEmpty())
    }

    @Test
    fun ac6PublicFactoryOnMockEngineAlsoEnforcesHttps() = runTest {
        val engine = MockEngine { respond("ok") }
        val client = createHttpClient(engine, config)
        assertFailsWith<CleartextRequestException> { client.get("http://www.youtube.com/") }
        assertEquals("ok", client.get("https://www.youtube.com/").bodyAsText())
        assertEquals(1, engine.requestHistory.size)
    }

    @Test
    fun ac7RedirectToHttpFailsAndIsNeverRequested() = runTest {
        val (client, engine) = client {
            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://www.youtube.com/plain"))
        }
        assertFailsWith<CleartextRequestException> { client.get("https://www.youtube.com/start") }
        assertEquals(listOf("https://www.youtube.com/start"), engine.requestHistory.map { it.url.toString() })
    }

    @Test
    fun ac7HttpsRedirectsAreFollowed() = runTest {
        val (client, engine) = client { request ->
            if (request.url.encodedPath == "/start") {
                respond("", HttpStatusCode.MovedPermanently, headersOf(HttpHeaders.Location, "/next"))
            } else {
                respond("done")
            }
        }
        assertEquals("done", client.get("https://www.youtube.com/start").bodyAsText())
        assertEquals(
            listOf("https://www.youtube.com/start", "https://www.youtube.com/next"),
            engine.requestHistory.map { it.url.toString() },
        )
    }

    @Test
    fun ac9HeadersLoggingNeverContainsSecretsOrBodies() = runTest {
        val sink = RecordingLogSink()
        val previousSink = Log.sink
        val previousLevel = Log.minLevel
        Log.sink = sink
        Log.minLevel = LogLevel.Verbose
        try {
            val (client, _) = client(config.copy(logLevel = HttpLogLevel.Headers)) {
                respond(
                    "RESPONSE-BODY-MARKER",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.SetCookie, "SID=SETCOOKIE-SECRET; Path=/"),
                )
            }
            client.post("https://oauth2.googleapis.com/token?access_token=QUERY-SECRET&v=1") {
                header(HttpHeaders.Authorization, "Bearer AUTH-SECRET")
                header(HttpHeaders.Cookie, "SID=COOKIE-SECRET")
                setBody("REQUEST-BODY-MARKER client_secret=BODY-SECRET")
            }.bodyAsText()
        } finally {
            Log.sink = previousSink
            Log.minLevel = previousLevel
        }
        val output = sink.entries.joinToString("\n") { it.message }
        assertTrue(output.isNotEmpty())
        assertTrue("oauth2.googleapis.com" in output, output)
        listOf("SECRET", "BODY-MARKER").forEach { assertFalse(it in output, "'$it' leaked:\n$output") }
    }

    @Test
    fun ac9NoLoggingWhenLevelIsNone() = runTest {
        val sink = RecordingLogSink()
        val previousSink = Log.sink
        val previousLevel = Log.minLevel
        Log.sink = sink
        Log.minLevel = LogLevel.Verbose
        try {
            client { respond("ok") }.first.get("https://www.youtube.com/")
        } finally {
            Log.sink = previousSink
            Log.minLevel = previousLevel
        }
        assertTrue(sink.entries.isEmpty())
    }

    @Test
    fun ac10RetriesIdempotentRequestsOn5xxUpToMaxRetries() = runTest {
        val (client, engine) = client { respond("", HttpStatusCode.ServiceUnavailable) }
        assertEquals(HttpStatusCode.ServiceUnavailable, client.get("https://www.youtube.com/").status)
        assertEquals(1 + config.maxRetries, engine.requestHistory.size)
    }

    @Test
    fun ac10SucceedsAfterTransient5xx() = runTest {
        var calls = 0
        val (client, engine) = client {
            if (calls++ == 0) respond("", HttpStatusCode.BadGateway) else respond("ok")
        }
        assertEquals("ok", client.get("https://www.youtube.com/").bodyAsText())
        assertEquals(2, engine.requestHistory.size)
    }

    @Test
    fun ac10DoesNotRetry4xx() = runTest {
        val (client, engine) = client { respond("", HttpStatusCode.NotFound) }
        assertEquals(HttpStatusCode.NotFound, client.get("https://www.youtube.com/").status)
        assertEquals(1, engine.requestHistory.size)
    }

    @Test
    fun ac10RetriesIoExceptionForIdempotentRequests() = runTest {
        var calls = 0
        val (client, engine) = client {
            if (calls++ == 0) throw IOException("connection reset") else respond("ok")
        }
        assertEquals("ok", client.get("https://www.youtube.com/").bodyAsText())
        assertEquals(2, calls)
    }

    @Test
    fun ac10NonIdempotentRequestsAreNotRetriedUnlessOptedIn() = runTest {
        var calls = 0
        val (client, _) = client {
            calls++
            respond("", HttpStatusCode.InternalServerError)
        }
        client.post("https://oauth2.googleapis.com/token")
        assertEquals(1, calls)

        calls = 0
        assertFailsWith<IOException> {
            val engine = MockEngine {
                calls++
                throw IOException("reset")
            }
            createHttpClient(engine, config, RetryDelay.None) {}.post("https://www.youtube.com/youtubei/v1/like/like")
        }
        assertEquals(1, calls)

        calls = 0
        client.post("https://www.youtube.com/youtubei/v1/browse") { retryNonIdempotent() }
        assertEquals(1 + config.maxRetries, calls)
    }

    @Test
    fun ac10CleartextExceptionIsNeverRetried() = runTest {
        var calls = 0
        val (client, _) = client {
            calls++
            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://www.youtube.com/"))
        }
        assertFailsWith<CleartextRequestException> { client.get("https://www.youtube.com/") }
        assertEquals(1, calls)
    }

    @Test
    fun ac10ZeroMaxRetriesDisablesRetries() = runTest {
        val (client, engine) = client(config.copy(maxRetries = 0)) { respond("", HttpStatusCode.ServiceUnavailable) }
        client.get("https://www.youtube.com/")
        assertEquals(1, engine.requestHistory.size)
    }

    @Test
    fun ac10TimeoutsFromConfigAreApplied() = runTest {
        val custom = config.copy(connectTimeout = 1.seconds, requestTimeout = 2.seconds, socketTimeout = 3.seconds)
        val (client, engine) = client(custom) { respond("ok") }
        client.get("https://www.youtube.com/")
        val timeout = assertNotNull(engine.requestHistory.single().getCapabilityOrNull(HttpTimeoutCapability))
        assertEquals(1_000L, timeout.connectTimeoutMillis)
        assertEquals(2_000L, timeout.requestTimeoutMillis)
        assertEquals(3_000L, timeout.socketTimeoutMillis)
    }

    @Test
    fun ac10RequestTimeoutFailsSlowRequests() = runTest {
        val (client, _) = client(config.copy(requestTimeout = 50.milliseconds, maxRetries = 0)) {
            kotlinx.coroutines.delay(10.seconds)
            respond("late")
        }
        assertFailsWith<io.ktor.client.plugins.HttpRequestTimeoutException> { client.get("https://www.youtube.com/") }
    }

    @Test
    fun ac11NoAuthorizationHeaderIsAdded() = runTest {
        val (client, engine) = client { respond("ok") }
        client.get("https://www.youtube.com/")
        client.post("https://oauth2.googleapis.com/token")
        client.get("https://sponsor.ajay.app/api/skipSegments/abcd")
        assertEquals(3, engine.requestHistory.size)
        engine.requestHistory.forEach { request ->
            assertFalse(request.headers.contains(HttpHeaders.Authorization), request.url.toString())
            assertEquals("Telvy/test", request.headers[HttpHeaders.UserAgent])
        }
    }

    @Test
    fun networkConfigRejectsInvalidValues() {
        assertFailsWith<IllegalArgumentException> { NetworkConfig("ua", maxRetries = -1) }
        assertFailsWith<IllegalArgumentException> { NetworkConfig("ua", connectTimeout = 0.seconds) }
    }
}
