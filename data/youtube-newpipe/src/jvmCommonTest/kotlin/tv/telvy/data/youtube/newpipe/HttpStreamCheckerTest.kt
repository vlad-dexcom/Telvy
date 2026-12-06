package tv.telvy.data.youtube.newpipe

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** signed-in-streams AC-15 (and AC-3 for `verify`): the stream check against a fake HTTP engine. */
class HttpStreamCheckerTest : LogCheckingTest() {
    private val requests = mutableListOf<HttpRequestData>()

    private fun checker(respond: suspend MockRequestHandleScope.() -> HttpResponseData): HttpStreamChecker {
        val engine = MockEngine { request ->
            requests += request
            respond()
        }
        val client = createHttpClient(engine, NetworkConfig(userAgent = "Telvy/1", maxRetries = 0))
        val downloader = KtorDownloader(client, 1_000)
        return HttpStreamChecker(downloader.client, TV_AGENT)
    }

    @Test
    fun ac15StatusMapping() = runTest {
        mapOf(
            HttpStatusCode.PartialContent to AppResult.Success(Unit),
            HttpStatusCode.OK to AppResult.Success(Unit),
            HttpStatusCode.Forbidden to AppResult.Failure(
                AppError.Unavailable(UnavailableReason.Unsupported, "streams rejected: 403"),
            ),
            HttpStatusCode.NotFound to AppResult.Failure(AppError.Http(404, "streams check")),
            HttpStatusCode.Gone to AppResult.Failure(AppError.Http(410, "streams check")),
            HttpStatusCode.TooManyRequests to AppResult.Failure(AppError.Http(429, "streams check")),
            HttpStatusCode.ServiceUnavailable to AppResult.Failure(AppError.Http(503, "streams check")),
        ).forEach { (status, expected) ->
            assertEquals(expected, checker { respond("x", status) }.check(URL), status.toString())
        }
    }

    @Test
    fun ac15OneRangeGetWithUserAgentOnly() = runTest {
        checker { respond("x", HttpStatusCode.PartialContent) }.check(URL)
        val request = requests.single()
        assertEquals("GET", request.method.value)
        assertEquals("bytes=0-0", request.headers[HttpHeaders.Range])
        assertEquals(TV_AGENT, request.headers[HttpHeaders.UserAgent])
        assertEquals(null, request.headers[HttpHeaders.Authorization])
        assertEquals(null, request.headers[HttpHeaders.Cookie])
        val names = request.headers.names().map { it.lowercase() }.toSet() - AllowedHeaders
        assertEquals(emptySet(), names)
    }

    @Test
    fun ac15LargeAndEndlessBodiesConsumeAtMostOneKibibyte() = runTest {
        val large = checker {
            respond(ByteArray(BIG), HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, BIG.toString()))
        }
        assertEquals(AppResult.Success(Unit), large.check(URL))
        val produced = AtomicLong()

        @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
        val endless = checker {
            val channel: ByteReadChannel = GlobalScope.writer(Dispatchers.IO) {
                val chunk = ByteArray(CHUNK)
                while (true) {
                    channel.writeFully(chunk)
                    produced.addAndGet(CHUNK.toLong())
                }
            }.channel
            respond(channel, HttpStatusCode.OK)
        }
        assertEquals(AppResult.Success(Unit), endless.check(URL))
        assertTrue(produced.get() < BIG, "the endless body was not drained: ${produced.get()} bytes")
    }

    @Test
    fun ac15OnlyHttpsOnAllowedHosts() = runTest {
        val checker = checker { respond("x", HttpStatusCode.PartialContent) }
        listOf("http://rr1.googlevideo.com/videoplayback?x=1", "https://evil.example.com/videoplayback").forEach {
            assertIs<AppError.Security>((checker.check(it) as AppResult.Failure).error)
        }
        assertEquals(0, requests.size)
    }

    private companion object {
        const val URL = "https://rr1---sn-test.googlevideo.com/videoplayback?expire=1&n=abc&sig=xyz"
        const val TV_AGENT = "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0)"
        const val BIG = 8 * 1024 * 1024
        const val CHUNK = 8 * 1024
        val AllowedHeaders = setOf("range", "user-agent", "accept", "accept-charset")
    }
}
