@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.data.youtube.innertube

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.http.parseQueryString
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.network.HttpLogLevel
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.core.security.Secret
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.core.testing.TestDispatcherProvider
import tv.telvy.data.auth.AccessTokenProvider
import tv.telvy.data.auth.AccountProfile
import tv.telvy.data.auth.AccountProfileSource
import tv.telvy.data.auth.DefaultAuthRepository
import tv.telvy.data.auth.DeviceFlowState
import tv.telvy.data.auth.TokenResult
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.fail
import kotlin.time.Clock
import kotlin.time.Instant

/** A scripted answer of the mock network. */
internal sealed interface Reply {
    data class Json(val status: Int, val body: String) : Reply

    data class Status(val status: Int) : Reply

    /** A 200 whose body is [bytes] long (no Content-Length, so only the streaming cap can stop it). */
    data class Large(val bytes: Long) : Reply

    data object Io : Reply

    /** Waits for [gate] before answering with [then] (a response that arrives later). */
    data class Gated(val gate: CompletableDeferred<Unit>, val then: Reply) : Reply

    data object Hang : Reply
}

/** A request seen by the mock network. */
internal class Sent(val method: String, val url: Url, val headers: Headers, val body: String?, val atMs: Long) {
    val endpoint: String get() = url.encodedPath.removePrefix("/youtubei/v1/")
    val key: String get() = FixtureFormat.requestKey(body)
    val authorization: String? get() = headers[HttpHeaders.Authorization]
    val isInnerTube: Boolean get() = url.host == TvClient.API_HOST && url.encodedPath.startsWith("/youtubei/v1/")
    val isStats: Boolean get() = url.host == TvClient.STATS_HOST
    val query: Map<String, String> get() = url.parameters.entries().associate { it.key to it.value.last() }
}

/**
 * Real [DefaultAuthRepository] (in-memory secure storage, fake device flow) and the innertube client on ONE
 * [MockEngine] that serves both the OAuth endpoints and the InnerTube fixtures, all on the virtual time of [scope]
 * (spec §4 test setup).
 */
@Suppress("TooManyFunctions")
internal class InnerTubeEnv(val scope: TestScope, val httpLogLevel: HttpLogLevel = HttpLogLevel.Headers) {
    val dispatcher = StandardTestDispatcher(scope.testScheduler)
    val dispatchers = TestDispatcherProvider(dispatcher)

    /** Installed as the process log sink at Verbose (AC-30 runs every test with the most verbose settings). */
    val logs = RecordingLogSink().also {
        Log.sink = it
        Log.minLevel = LogLevel.Verbose
    }
    val clock = object : Clock {
        override fun now(): Instant = Instant.fromEpochMilliseconds(EPOCH_MS + scope.testScheduler.currentTime)
    }

    /** Every request except OAuth ones, in order. */
    val sent = mutableListOf<Sent>()
    val oauthRequests = mutableListOf<Sent>()
    val unexpected = mutableListOf<String>()
    private val fixtures = ArrayDeque<Exchange>()

    /** Checked before fixtures; return null to fall through. */
    var script: (Sent) -> Reply? = { null }
    var statsReply: (Sent) -> Reply = { Reply.Status(HTTP_NO_CONTENT) }

    /** Access tokens issued per account name; the last one is current. */
    val issued = mutableMapOf<String, MutableList<String>>()
    private var signingIn = "a"
    private val refreshOwner = mutableMapOf<String, String>()
    var refreshReply: ((name: String) -> Reply)? = null

    /** Virtual time at which a [Reply.Hang] request was cancelled. */
    var hangCancelledAtMs: Long? = null

    val engine = MockEngine(
        MockEngineConfig().apply {
            dispatcher = this@InnerTubeEnv.dispatcher
            addHandler { handle(this, it) }
        },
    )
    val networkConfig = NetworkConfig(userAgent = "Telvy/test", logLevel = httpLogLevel)
    private val profiles = AccountProfileSource {
        AppResult.Success(AccountProfile("ext-$signingIn", "Test $signingIn", null, null))
    }
    val repository = DefaultAuthRepository(
        storage = InMemorySecureStorage(),
        oauthHttpClient = createHttpClient(engine, networkConfig),
        profileSource = profiles,
        clock = clock,
        dispatchers = dispatchers,
        scope = scope.backgroundScope,
    )

    /** Token provider seen by the innertube instance; tests may replace the pre-flight answer. */
    var preflightOverride: TokenResult? = null
    private val tokenProvider = object : AccessTokenProvider {
        override suspend fun accessToken(accountId: String): TokenResult =
            preflightOverride ?: repository.accessToken(accountId)

        override suspend fun refreshAfterRejection(accountId: String, rejected: Secret): TokenResult =
            repository.refreshAfterRejection(accountId, rejected)
    }

    fun youtube(config: InnerTubeConfig = Config): InnerTubeAuthenticatedYouTube =
        InnerTubeFactory.create(
            engine = engine,
            networkConfig = networkConfig,
            config = config,
            authRepository = repository,
            tokenProvider = tokenProvider,
            dispatchers = dispatchers,
            clock = clock,
            scope = scope.backgroundScope,
        )

    fun load(vararg scenarios: String) {
        scenarios.forEach { fixtures.addAll(FixtureFormat.scenario(it)) }
    }

    /** Only the first [count] exchanges of [scenario]. */
    fun load(scenario: String, count: Int) {
        fixtures.addAll(FixtureFormat.scenario(scenario).take(count))
    }

    fun fixture(scenario: String, index: Int): Exchange = FixtureFormat.scenario(scenario)[index]

    /** Signs [name] in through the device flow; it becomes the active account. Returns its account ID. */
    suspend fun signIn(name: String): String {
        signingIn = name
        val terminal = repository.signIn().first { it is DeviceFlowState.SignedIn || it is DeviceFlowState.Failed }
        return assertIs<DeviceFlowState.SignedIn>(terminal).account.id
    }

    fun token(name: String): String = issued.getValue(name).last()

    val innerTube: List<Sent> get() = sent.filter { it.isInnerTube }
    val stats: List<Sent> get() = sent.filter { it.isStats }

    fun assertNoUnexpectedRequests() = assertEquals(emptyList(), unexpected, "unexpected requests")

    private suspend fun handle(handler: MockRequestHandleScope, request: HttpRequestData): HttpResponseData {
        val body = when (val content = request.body) {
            is TextContent -> content.text
            is OutgoingContent.ByteArrayContent -> content.bytes().decodeToString()
            else -> null
        }
        val record = Sent(request.method.value, request.url, request.headers, body, scope.testScheduler.currentTime)
        if (request.url.host == "oauth2.googleapis.com") {
            oauthRequests += record
            return respond(handler, oauth(request.url.encodedPath, body.orEmpty()))
        }
        sent += record
        val reply = script(record) ?: when {
            record.isStats -> statsReply(record)
            else -> replay(record)
        }
        return respond(handler, reply)
    }

    private fun replay(record: Sent): Reply {
        val next = fixtures.firstOrNull()
        if (next == null || next.endpoint != record.endpoint || next.key != record.key) {
            unexpected += "${record.method} ${record.endpoint} [${record.key}]"
            return Reply.Status(HTTP_UNEXPECTED)
        }
        fixtures.removeFirst()
        return Reply.Json(next.status, next.body)
    }

    private fun oauth(path: String, form: String): Reply {
        val params = parseQueryString(form)
        return when {
            path == "/device/code" -> Reply.Json(
                HTTP_OK,
                """{"device_code":"$DEVICE_CODE","user_code":"ABCD-EFGH","expires_in":1800,"interval":5,""" +
                    """"verification_url":"https://www.google.com/device"}""",
            )
            path == "/revoke" -> Reply.Json(HTTP_OK, "{}")
            params["grant_type"] == "refresh_token" -> {
                val name = refreshOwner.getValue(params["refresh_token"].orEmpty())
                refreshReply?.invoke(name) ?: tokens(name, refresh = null)
            }
            else -> tokens(signingIn, refresh = "1//synthetic-refresh-$signingIn").also {
                refreshOwner["1//synthetic-refresh-$signingIn"] = signingIn
            }
        }
    }

    private fun tokens(name: String, refresh: String?): Reply {
        val list = issued.getOrPut(name) { mutableListOf() }
        val access = "ya29.synthetic-access-$name-${list.size + 1}"
        list += access
        val refreshPart = refresh?.let { ""","refresh_token":"$it"""" }.orEmpty()
        return Reply.Json(
            HTTP_OK,
            """{"access_token":"$access","expires_in":3600,"token_type":"Bearer","scope":"s"$refreshPart}""",
        )
    }

    private suspend fun respond(handler: MockRequestHandleScope, reply: Reply): HttpResponseData = when (reply) {
        is Reply.Json -> handler.respond(
            reply.body,
            HttpStatusCode.fromValue(reply.status),
            headersOf(HttpHeaders.ContentType, "application/json"),
        )
        is Reply.Status -> handler.respond("", HttpStatusCode.fromValue(reply.status))
        is Reply.Large -> handler.respond(ByteReadChannel(ByteArray(reply.bytes.toInt()) { ' '.code.toByte() }))
        Reply.Io -> throw IOException("connection reset")
        Reply.Hang -> try {
            awaitCancellation()
        } finally {
            hangCancelledAtMs = scope.testScheduler.currentTime
        }
        is Reply.Gated -> {
            reply.gate.await()
            respond(handler, reply.then)
        }
    }

    companion object {
        const val EPOCH_MS = 1_800_000_000_000L
        const val HTTP_OK = 200
        const val HTTP_NO_CONTENT = 204
        const val HTTP_UNEXPECTED = 599
        const val DEVICE_CODE = "AH-synthetic-device-code"
        val Config = InnerTubeConfig(languageTag = "en", country = "US")
    }
}

internal fun <T> AppResult<T>.success(): T = when (this) {
    is AppResult.Success -> value
    is AppResult.Failure -> fail("expected Success, got ${error::class.simpleName}: ${error.message}")
}

internal fun AppResult<*>.failure(): AppError = when (this) {
    is AppResult.Success -> fail("expected Failure, got Success")
    is AppResult.Failure -> error
}

/** Runs [block] with a fresh environment; fails on any request no fixture or script expected. */
internal fun envTest(
    httpLogLevel: HttpLogLevel = HttpLogLevel.Headers,
    block: suspend InnerTubeEnv.() -> Unit,
) = runTest {
    val env = InnerTubeEnv(this, httpLogLevel)
    env.block()
    env.assertNoUnexpectedRequests()
}

/** IDs of the synthetic fixtures (tools/generate_synthetic_fixtures.py). */
internal object Synthetic {
    fun video(n: Int): VideoId = VideoId("synthVid%03d".format(n))

    val channel1 = ChannelId("UCx1Synthetic0Channel001")
    val channel2 = ChannelId("UCx1Synthetic0Channel002")
    val privatePlaylist = PlaylistId("PLsyntheticPrivate01")
    val publicPlaylist = PlaylistId("PLsyntheticPublic001")
    val watchLater = PlaylistId("WL")
    val liked = PlaylistId("LL")
}
