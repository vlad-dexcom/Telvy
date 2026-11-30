@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.data.auth

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.Url
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.http.parseQueryString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.io.IOException
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.network.HttpLogLevel
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.core.security.Secret
import tv.telvy.core.security.SecureStorage
import tv.telvy.core.security.SecureStorageUnavailableException
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.core.testing.TestDispatcherProvider
import kotlin.time.Clock
import kotlin.time.Instant

const val Access1 = "ya29.access-token-one-AAAA"
const val Access2 = "ya29.access-token-two-BBBB"
const val Refresh1 = "1//refresh-token-one-CCCC"
const val Refresh2 = "1//refresh-token-two-DDDD"
const val DeviceCodeValue = "AH-device-code-EEEE"
const val UserCode = "ABCD-EFGH"
const val Email = "someone.private@gmail.com"

/** Secure storage that exposes its keys and can be told to fail on specific writes. */
class TestSecureStorage : SecureStorage {
    private val mutex = Mutex()
    val values = mutableMapOf<String, ByteArray>()
    var available = true
    var failPut: (String) -> Boolean = { false }

    /** While non-null, put/remove of keys matching [gateOn] suspend until it completes (a slow keyring). */
    var gate: CompletableDeferred<Unit>? = null
    var gateOn: (String) -> Boolean = { false }

    val keys: Set<String> get() = values.keys.toSet()

    fun string(key: String): String? = values[key]?.decodeToString()

    override suspend fun put(key: String, value: ByteArray) {
        passGate(key)
        mutex.withLock {
            check()
            if (failPut(key)) throw SecureStorageUnavailableException("injected failure")
            values[key] = value.copyOf()
        }
    }

    override suspend fun get(key: String): ByteArray? = mutex.withLock {
        check()
        values[key]?.copyOf()
    }

    override suspend fun remove(key: String) {
        passGate(key)
        mutex.withLock {
            check()
            values.remove(key)
        }
    }

    private suspend fun passGate(key: String) {
        if (gateOn(key)) gate?.await()
    }

    override suspend fun isAvailable(): Boolean = available

    private fun check() {
        if (!available) throw SecureStorageUnavailableException("unavailable")
    }
}

sealed interface Reply {
    data class Json(val status: Int, val body: String) : Reply
    data object Io : Reply

    /** A non-IO failure inside the client (e.g. a plugin or serialization bug), not a network error. */
    data object Crash : Reply
    data object Hang : Reply
}

fun ok(body: String) = Reply.Json(200, body)

fun oauthError(code: String, status: Int = 400) = Reply.Json(status, """{"error":"$code"}""")

fun tokens(access: String = Access1, refresh: String? = Refresh1, expiresIn: Int = 3600) = ok(
    buildString {
        append("""{"access_token":"$access","expires_in":$expiresIn,"scope":"s","token_type":"Bearer"""")
        if (refresh != null) append(""","refresh_token":"$refresh"""")
        append("}")
    },
)

fun deviceCode(
    interval: Int? = 5,
    expiresIn: Int = 1800,
    verificationUrl: String = "https://www.google.com/device",
    complete: String? = null,
) = ok(
    buildString {
        append("""{"device_code":"$DeviceCodeValue","user_code":"$UserCode","expires_in":$expiresIn""")
        append(""","verification_url":"$verificationUrl"""")
        if (interval != null) append(""","interval":$interval""")
        if (complete != null) append(""","verification_uri_complete":"$complete"""")
        append("}")
    },
)

class Recorded(val url: Url, val form: Parameters, val headers: Headers, val atMs: Long) {
    val path: String get() = url.encodedPath
}

/** Scripted Google endpoints. Unscripted polls answer authorization_pending. */
class FakeGoogle(private val scope: TestScope) {
    val requests = mutableListOf<Recorded>()
    var deviceCodeReply: Reply = deviceCode()
    val pollReplies = ArrayDeque<Reply>()
    val refreshReplies = ArrayDeque<Reply>()
    var defaultRefresh: Reply = tokens(Access2, refresh = null)
    var revokeReply: Reply = ok("{}")
    var otherReply: (HttpRequestData) -> Reply = { ok("{}") }

    fun on(path: String): List<Recorded> = requests.filter { it.path == path }

    val polls: List<Recorded>
        get() = on("/token").filter { it.form["grant_type"] == YouTubeTvOAuthClient.DEVICE_GRANT_TYPE }
    val refreshes: List<Recorded> get() = on("/token").filter { it.form["grant_type"] == "refresh_token" }
    val revokes: List<Recorded> get() = on("/revoke")

    suspend fun handle(scope: MockRequestHandleScope, request: HttpRequestData): HttpResponseData {
        val form = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString()
            ?.let { parseQueryString(it) } ?: Parameters.Empty
        requests += Recorded(request.url, form, request.headers, this.scope.testScheduler.currentTime)
        val reply = when {
            request.url.host != "oauth2.googleapis.com" -> otherReply(request)
            request.url.encodedPath == "/device/code" -> deviceCodeReply
            request.url.encodedPath == "/revoke" -> revokeReply
            form["grant_type"] == "refresh_token" -> refreshReplies.removeFirstOrNull() ?: defaultRefresh
            else -> pollReplies.removeFirstOrNull() ?: oauthError("authorization_pending", 428)
        }
        return when (reply) {
            is Reply.Json -> scope.respond(
                reply.body,
                HttpStatusCode.fromValue(reply.status),
                headersOf(HttpHeaders.ContentType, "application/json"),
            )
            Reply.Io -> throw IOException("connection reset")
            Reply.Crash -> throw IllegalStateException("client bug")
            Reply.Hang -> awaitCancellation()
        }
    }
}

class FakeProfiles(var result: AppResult<AccountProfile> = AppResult.Success(profile())) : AccountProfileSource {
    val tokens = mutableListOf<Secret>()

    override suspend fun fetch(accessToken: Secret): AppResult<AccountProfile> {
        tokens += accessToken
        return result
    }
}

fun profile(externalId: String = "gaia-1", name: String = "Jane Doe", email: String? = Email) =
    AccountProfile(externalId, name, email, "https://yt3.ggpht.com/avatar=s88")

val profileFailure: AppResult<AccountProfile> = AppResult.Failure(AppError.Network("offline"))

/** Everything a repository test needs, on the virtual time of [scope]. */
class AuthEnv(val scope: TestScope, logLevel: HttpLogLevel = HttpLogLevel.None) {
    val dispatcher = StandardTestDispatcher(scope.testScheduler)

    /** Installed as the process log sink (the Android host default would call the unmocked android.util.Log). */
    val logs = RecordingLogSink().also { Log.sink = it }
    val storage = TestSecureStorage()
    val google = FakeGoogle(scope)
    val profiles = FakeProfiles()
    val clock = object : Clock {
        override fun now(): Instant = Instant.fromEpochMilliseconds(EPOCH_MS + scope.testScheduler.currentTime)
    }
    val engine = MockEngine(
        MockEngineConfig().apply {
            dispatcher = this@AuthEnv.dispatcher
            addHandler { google.handle(this, it) }
        },
    )
    val client: HttpClient = createHttpClient(engine, NetworkConfig(userAgent = "Telvy/test", logLevel = logLevel))

    fun repository(storage: SecureStorage = this.storage): DefaultAuthRepository = DefaultAuthRepository(
        storage = storage,
        oauthHttpClient = client,
        profileSource = profiles,
        clock = clock,
        dispatchers = TestDispatcherProvider(dispatcher),
        scope = scope.backgroundScope,
    )

    companion object {
        const val EPOCH_MS = 1_800_000_000_000L
    }
}

fun idFor(externalId: String): String = SignInCoordinator.accountId(externalId)

/** Loading runs in the background scope, which `advanceUntilIdle` does not drive; any suspend call awaits it. */
suspend fun DefaultAuthRepository.awaitLoaded(): DefaultAuthRepository = also { isSecureStorageAvailable() }
