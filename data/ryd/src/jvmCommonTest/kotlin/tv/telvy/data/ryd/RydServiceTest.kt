@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.ryd

import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.engine.mock.respondOk
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.get
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.model.VideoId
import tv.telvy.core.network.HttpLogLevel
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.testing.FakeClock
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.core.testing.TestDispatcherProvider
import tv.telvy.data.thirdparty.api.VideoVotes
import tv.telvy.data.thirdparty.testing.RecordingEngine
import tv.telvy.data.thirdparty.testing.ThirdPartyFixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private typealias Handler = suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData

private class RydEnv(scope: TestScope) {
    val logs = RecordingLogSink().also {
        Log.sink = it
        Log.minLevel = LogLevel.Verbose
    }
    var handler: Handler = { respondJson(ThirdPartyFixtures.rydVotes()) }
    private val dispatcher = StandardTestDispatcher(scope.testScheduler)
    val recording = RecordingEngine({ request -> handler(this, request) }, dispatcher)
    val settings = InMemorySettings()
    val clock = FakeClock(Instant.fromEpochSeconds(1_800_000_000))
    var clientsCreated = 0
    val service = RydService(
        httpClient = {
            clientsCreated++
            createRydHttpClient(config, recording.engine)
        },
        settings = settings,
        dispatchers = TestDispatcherProvider(dispatcher),
        clock = clock,
        scope = scope.backgroundScope,
    )
    val requests get() = recording.requests

    companion object {
        val config = NetworkConfig(userAgent = "Telvy/test", maxRetries = 0, logLevel = HttpLogLevel.Headers)
    }
}

private fun MockRequestHandleScope.respondJson(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
    respond(body, status, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))

private fun synthetic(name: String): String =
    checkNotNull(ThirdPartyFixtures::class.java.getResource("/thirdparty/$name")).readText()

@Suppress("TooManyFunctions")
class RydServiceTest {
    private val video = ThirdPartyFixtures.videoId
    private val synthetic = VideoId("Synthetic_1")

    private fun envTest(enabled: Boolean = true, block: suspend RydEnv.(TestScope) -> Unit) = runTest {
        RydEnv(this).apply { if (enabled) settings.set(AppSettings.ReturnDislikeEnabled, true) }.block(this)
    }

    @Test
    fun ac17FixtureVotesFromTheOnlyRequestWithTheVideoId() = envTest {
        assertEquals(VideoVotes(video, likes = 14300, dislikes = 81), service.votes(video))
        val request = requests.single()
        assertEquals(HttpMethod.Get, request.method)
        assertEquals("https://returnyoutubedislikeapi.com/votes?videoId=${video.value}", request.url.toString())
    }

    @Test
    fun ac6DisabledByDefaultMakesNoRequestAndNeverCreatesTheClient() = envTest(enabled = false) {
        assertNull(service.votes(video))
        assertTrue(requests.isEmpty())
        assertEquals(0, clientsCreated)
    }

    @Test
    fun ac18InvalidAnswersGiveNullAndAreNotCached() = envTest {
        listOf(
            "ryd-mismatch.synthetic.json",
            "ryd-negative.synthetic.json",
            "ryd-missing-dislikes.synthetic.json",
        ).forEach { name ->
            handler = { respondJson(synthetic(name)) }
            assertNull(service.votes(synthetic), name)
        }
        handler = { respondJson("{\"id\": ") }
        assertNull(service.votes(synthetic))
        handler = { respondError(HttpStatusCode.BadGateway) }
        assertNull(service.votes(synthetic))
        val oversize = ByteArray(16 * 1024 + 1) { ' '.code.toByte() }
        handler = { respond(oversize) }
        assertNull(service.votes(synthetic))
        handler = { respond(ByteReadChannel(oversize)) }
        assertNull(service.votes(synthetic))
        assertEquals(7, requests.size)
        handler = { respondJson(synthetic("ryd-no-likes.synthetic.json")) }
        assertEquals(VideoVotes(synthetic, likes = null, dislikes = 5), service.votes(synthetic))
        assertEquals(8, requests.size)
    }

    @Test
    fun ac18DeletedVideoGivesNull() = envTest {
        handler = { respondJson(synthetic("ryd-deleted.synthetic.json")) }
        assertNull(service.votes(synthetic))
    }

    @Test
    fun ac18NotFoundAndBadRequestAreCachedNull() = envTest {
        handler = { respondError(HttpStatusCode.NotFound) }
        assertNull(service.votes(video))
        assertNull(service.votes(video))
        handler = { respondError(HttpStatusCode.BadRequest) }
        assertNull(service.votes(synthetic))
        assertNull(service.votes(synthetic))
        assertEquals(2, requests.size)
    }

    @Test
    fun ac18ResultsAreCachedForTenMinutes() = envTest {
        service.votes(video)
        clock.advanceBy(9.minutes)
        service.votes(video)
        assertEquals(1, requests.size)
        clock.advanceBy(1.minutes)
        service.votes(video)
        assertEquals(2, requests.size)
    }

    @Test
    fun disablingRydClearsTheCache() = envTest { scope ->
        service.votes(video)
        settings.set(AppSettings.ReturnDislikeEnabled, false)
        scope.runCurrent()
        assertNull(service.votes(video))
        settings.set(AppSettings.ReturnDislikeEnabled, true)
        scope.runCurrent()
        service.votes(video)
        assertEquals(2, requests.size)
    }

    @Test
    fun tooManyRequestsSuspendsTheService() = envTest {
        handler = { respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "30")) }
        assertNull(service.votes(video))
        handler = { respondJson(ThirdPartyFixtures.rydVotes()) }
        clock.advanceBy(29.seconds)
        assertNull(service.votes(video))
        assertEquals(1, requests.size)
        clock.advanceBy(1.seconds)
        assertEquals(81, service.votes(video)?.dislikes)
    }

    @Test
    fun ac8SetCookieIsNeverSentBack() = runTest {
        val engine = RecordingEngine({ respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.SetCookie, "a=b")) })
        createRydHttpClient(RydEnv.config, engine.engine).use { client ->
            repeat(2) { client.get("https://returnyoutubedislikeapi.com/votes?videoId=x") }
        }
        engine.requests.forEach { assertNull(it.headers[HttpHeaders.Cookie]) }
        assertEquals(2, engine.requests.size)
    }

    @Test
    fun ac9OtherHostsAndCrossHostRedirectsNeverReachTheEngine() = runTest {
        val engine = RecordingEngine({ request ->
            if (request.url.host == "returnyoutubedislikeapi.com") {
                respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://evil.com/x"))
            } else {
                respondOk()
            }
        })
        createRydHttpClient(RydEnv.config, engine.engine).use { client ->
            listOf(
                "https://returnyoutubedislikeapi.com.evil.com/votes",
                "https://evil.com/returnyoutubedislikeapi.com",
                "https://sponsor.ajay.app/votes",
            ).forEach { assertFailsWith<ThirdPartyHostException>(it) { client.get(it) } }
            assertFailsWith<ThirdPartyHostException> { client.get("https://returnyoutubedislikeapi.com/votes") }
        }
        assertEquals(listOf("returnyoutubedislikeapi.com"), engine.requests.map { it.url.host })
    }

    /** Spec §3.2 rule 3: a 5xx `Retry-After` is ignored, so one retry waits at most the capped backoff. */
    @Test
    fun serverErrorRetryIgnoresRetryAfter() = runTest {
        var calls = 0
        val engine = RecordingEngine(
            {
                if (calls++ == 0) {
                    respond("", HttpStatusCode.ServiceUnavailable, headersOf(HttpHeaders.RetryAfter, "86400"))
                } else {
                    respondOk("{}")
                }
            },
            StandardTestDispatcher(testScheduler),
        )
        createRydHttpClient(RydEnv.config.copy(maxRetries = 1), engine.engine).use { client ->
            val start = testScheduler.currentTime
            assertEquals(HttpStatusCode.OK, client.get("https://returnyoutubedislikeapi.com/votes?videoId=x").status)
            assertTrue(testScheduler.currentTime - start <= 61_000, "waited for Retry-After")
        }
        assertEquals(2, engine.requests.size)
    }

    @Test
    fun ac29LogsContainNoVideoIdOrUrl() = envTest {
        service.votes(video)
        handler = { respondError(HttpStatusCode.InternalServerError) }
        service.votes(synthetic)
        handler = { respondJson(synthetic("ryd-mismatch.synthetic.json")) }
        service.votes(synthetic)
        handler = { error("network down") }
        service.votes(synthetic)
        handler = { respondError(HttpStatusCode.TooManyRequests) }
        service.votes(synthetic)
        assertTrue(logs.entries.any { it.level == LogLevel.Warn }, "module logging was not active")
        assertFalse(logs.entries.any { it.tag == "HTTP" }, "HTTP logging must be off")
        val logged = logs.entries.joinToString("\n") { "${it.message} ${it.throwable?.message.orEmpty()}" }
        listOf(video.value, synthetic.value, "Synthetic_2", "returnyoutubedislikeapi", "votes?")
            .forEach { assertFalse(it in logged, "log contains $it") }
    }
}
