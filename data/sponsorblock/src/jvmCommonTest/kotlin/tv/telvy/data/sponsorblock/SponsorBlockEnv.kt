package tv.telvy.data.sponsorblock

import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.model.VideoId
import tv.telvy.core.network.HttpLogLevel
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.testing.FakeClock
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.core.testing.TestDispatcherProvider
import tv.telvy.data.thirdparty.testing.FakeSponsorBlockCategories
import tv.telvy.data.thirdparty.testing.RecordingEngine
import tv.telvy.data.thirdparty.testing.ThirdPartyFixtures
import kotlin.time.Instant

internal typealias Handler = suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData

/**
 * A [SponsorBlockService] on a [RecordingEngine] driven by the test scheduler (requests, delays and the 10 s timeout
 * run in virtual time). Logs go to [logs] at Verbose; the network config asks for header logging, which the client
 * factory must turn off (AC-29).
 */
internal class SponsorBlockEnv(scope: TestScope) {
    val logs = RecordingLogSink().also {
        Log.sink = it
        Log.minLevel = LogLevel.Verbose
    }
    var handler: Handler = { respondJson(ThirdPartyFixtures.sponsorBlockBucket()) }
    private val dispatcher = StandardTestDispatcher(scope.testScheduler)
    val recording = RecordingEngine({ request -> handler(this, request) }, dispatcher)
    val settings = InMemorySettings()
    val categories = FakeSponsorBlockCategories()
    val clock = FakeClock(Instant.fromEpochSeconds(1_800_000_000))
    var clientsCreated = 0
        private set

    val service = SponsorBlockService(
        httpClient = {
            clientsCreated++
            createSponsorBlockHttpClient(testConfig, recording.engine)
        },
        settings = settings,
        categories = categories,
        dispatchers = TestDispatcherProvider(dispatcher),
        clock = clock,
        scope = scope.backgroundScope,
    )

    val requests: List<HttpRequestData> get() = recording.requests
    val lookups: List<HttpRequestData> get() = requests.filter { it.url.encodedPath.startsWith("/api/skipSegments/") }
    val pings: List<HttpRequestData> get() = requests.filter { it.url.encodedPath == "/api/viewedVideoSponsorTime" }

    companion object {
        val testConfig = NetworkConfig(userAgent = "Telvy/test", maxRetries = 0, logLevel = HttpLogLevel.Headers)
        val synthetic = VideoId("Synthetic_1")
    }
}

internal fun MockRequestHandleScope.respondJson(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
    respond(body, status, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))

internal fun synthetic(name: String): String =
    checkNotNull(ThirdPartyFixtures::class.java.getResource("/thirdparty/$name")).readText()

internal fun HttpRequestData.bodyText(): String = when (val content = body) {
    is TextContent -> content.text
    is ByteArrayContent -> content.bytes().decodeToString()
    is OutgoingContent.NoContent -> ""
    else -> error("unexpected body ${content::class}")
}

internal fun Headers.allValues(): List<String> = entries().flatMap { it.value }
