package tv.telvy.data.dearrow

import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.network.HttpLogLevel
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.testing.FakeClock
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.core.testing.TestDispatcherProvider
import tv.telvy.data.thirdparty.testing.RecordingEngine
import tv.telvy.data.thirdparty.testing.ThirdPartyFixtures
import kotlin.time.Instant

internal typealias Handler = suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData

internal class DeArrowEnv(scope: TestScope) {
    val logs = RecordingLogSink().also {
        Log.sink = it
        Log.minLevel = LogLevel.Verbose
    }
    var handler: Handler = { respondJson(ThirdPartyFixtures.deArrowBucket()) }
    private val dispatcher = StandardTestDispatcher(scope.testScheduler)
    val recording = RecordingEngine({ request -> handler(this, request) }, dispatcher)
    val settings = InMemorySettings()
    val clock = FakeClock(Instant.fromEpochSeconds(1_800_000_000))
    var clientsCreated = 0
        private set
    val service = DeArrowService(
        httpClient = {
            clientsCreated++
            createDeArrowHttpClient(config, recording.engine)
        },
        settings = settings,
        dispatchers = TestDispatcherProvider(dispatcher),
        clock = clock,
        scope = scope.backgroundScope,
    )
    val requests: List<HttpRequestData> get() = recording.requests

    companion object {
        val config = NetworkConfig(userAgent = "Telvy/test", maxRetries = 0, logLevel = HttpLogLevel.Headers)
    }
}

internal fun MockRequestHandleScope.respondJson(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
    respond(body, status, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))

internal fun synthetic(name: String): String =
    checkNotNull(ThirdPartyFixtures::class.java.getResource("/thirdparty/$name")).readText()
