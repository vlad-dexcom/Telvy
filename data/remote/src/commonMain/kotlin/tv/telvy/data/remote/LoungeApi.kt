package tv.telvy.data.remote

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.api.SendingRequest
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.encodedPath
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import io.ktor.http.takeFrom
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * HttpClient for the Lounge (§3.9): the core factory (HTTPS-only, no downgrade redirects) plus [LoungeHostGuard]; no
 * `GoogleAuth` plugin and no cookie storage, so no `Authorization` or `Cookie` header is ever sent; HTTP logging off
 * (bind URLs carry the screen's lounge `id`).
 */
public fun createLoungeHttpClient(config: NetworkConfig, engine: HttpClientEngine? = null): HttpClient {
    val quiet = config.copy(logLevel = tv.telvy.core.network.HttpLogLevel.None)
    val block: io.ktor.client.HttpClientConfig<*>.() -> Unit = { install(LoungeHostGuard) }
    return if (engine == null) createHttpClient(quiet, block) else createHttpClient(engine, quiet, block)
}

/** Fails every request (and redirect hop) not addressed to `https://www.youtube.com/api/lounge/` before sending. */
internal val LoungeHostGuard = createClientPlugin("LoungeHostGuard") {
    fun check(url: URLBuilder) {
        val defaultPort = url.port == 0 || url.port == URLProtocol.HTTPS.defaultPort
        val path = url.encodedPath
        val origin = url.protocol == URLProtocol.HTTPS && url.host == LoungeApi.HOST && defaultPort
        val lounge = path.startsWith(LoungeApi.PATH_PREFIX) && ".." !in path
        if (!origin || !lounge) throw LoungeHostException()
    }
    onRequest { request, _ -> check(request.url) }
    on(SendingRequest) { request, _ -> check(request.url) }
}

/** Not an IOException, so the core retry policy never repeats it. */
internal class LoungeHostException : IllegalStateException("Lounge request to a host that is not allowed")

/** Non-2xx Lounge response (status only; the body is never kept, it may echo the token). */
internal class LoungeHttpException(val status: Int) : Exception("Lounge HTTP $status")

@Serializable
private class TokenBatch(val screens: List<TokenScreen> = emptyList())

@Serializable
private class TokenScreen(val screenId: String? = null, val loungeToken: String? = null, val expiration: Long? = null)

/** Bind session parameters (`SID`, `gsessionid`). Never logged. */
internal class BindSession(val sid: String, val gsessionid: String) {
    override fun toString(): String = "BindSession(***)"
}

/** One outgoing message (`req<N>__sc` + `req<N>_<field>`). */
internal class OutgoingMessage(val name: String, val fields: Map<String, String>) {
    override fun toString(): String = "OutgoingMessage($name)"
}

/** The §3.3 Lounge endpoints. Every value is validated (V1, V7) before it is returned. */
@Suppress("TooManyFunctions")
internal class LoungeApi(private val client: HttpClient, private val screenName: String) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun generateScreenId(): String {
        val body = call(HttpMethod.Get, "pairing/generate_screen_id").trim()
        if (!Validation.isScreenId(body)) throw LoungeProtocolException("Invalid screen ID")
        return body
    }

    suspend fun loungeToken(screenId: String): LoungeToken {
        val body = call(HttpMethod.Post, "pairing/get_lounge_token_batch", form = mapOf("screen_ids" to screenId))
        val screen = try {
            json.decodeFromString<TokenBatch>(body).screens.firstOrNull()
        } catch (_: SerializationException) {
            null
        }
        val token = screen?.loungeToken?.takeIf { screen.screenId == screenId && Validation.isLoungeToken(it) }
        val expiration = screen?.expiration
        if (token == null || expiration == null) throw LoungeProtocolException("Invalid lounge token")
        return LoungeToken(token, Instant.fromEpochMilliseconds(expiration))
    }

    suspend fun pairingCode(identity: ScreenIdentity, token: LoungeToken): String {
        val body = call(
            HttpMethod.Post,
            "pairing/get_pairing_code",
            query = mapOf("ctx" to "pair"),
            form = pairingForm(identity) + ("lounge_token" to token.token),
        ).trim()
        if (!Validation.isLinkCode(body)) throw LoungeProtocolException("Invalid link code")
        return body
    }

    suspend fun registerPairingCode(identity: ScreenIdentity, pairingCode: String) {
        val form = pairingForm(identity) + ("pairing_code" to pairingCode)
        call(HttpMethod.Post, "pairing/register_pairing_code", form = form)
    }

    /** `POST bc/bind` without SID: opens a session; the body holds the first chunks (`c`, `S`, `loungeStatus`, …). */
    suspend fun openBind(identity: ScreenIdentity, token: LoungeToken, rid: Long): List<LoungeMessage> {
        val body = call(
            HttpMethod.Post,
            "bc/bind",
            query = bindQuery(identity, token) + mapOf("RID" to rid.toString(), "CVER" to "1"),
            form = mapOf("count" to "0"),
        )
        return LoungeFraming.parseBody(body)
    }

    /** Long poll; [onChunk] is called for every chunk until the server ends the response. */
    suspend fun poll(
        identity: ScreenIdentity,
        token: LoungeToken,
        session: BindSession,
        aid: Long,
        onChunk: suspend (List<LoungeMessage>) -> Unit,
    ) {
        val query = bindQuery(identity, token) + sessionQuery(session) + mapOf(
            "RID" to "rpc",
            "AID" to aid.toString(),
            "CI" to "0",
            "TYPE" to "xmlhttp",
        )
        client.prepareRequest {
            request(HttpMethod.Get, "bc/bind", query, null)
            timeout {
                requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                socketTimeoutMillis = POLL_SOCKET_TIMEOUT.inWholeMilliseconds
            }
        }.execute { response ->
            if (!response.status.isSuccess()) throw LoungeHttpException(response.status.value)
            val channel: ByteReadChannel = response.bodyAsChannel()
            while (true) {
                val messages = LoungeFraming.readChunk(channel) ?: break
                onChunk(messages)
            }
        }
    }

    /** Outgoing `POST bc/bind` with `count`, `ofs` and `req<N>_*` fields. */
    @Suppress("LongParameterList")
    suspend fun send(
        identity: ScreenIdentity,
        token: LoungeToken,
        session: BindSession,
        rid: Long,
        aid: Long,
        ofs: Long,
        messages: List<OutgoingMessage>,
    ) {
        val form = buildMap {
            put("count", messages.size.toString())
            put("ofs", ofs.toString())
            messages.forEachIndexed { i, m ->
                put("req${i}__sc", m.name)
                m.fields.forEach { (k, v) -> put("req${i}_$k", v) }
            }
        }
        val query = bindQuery(identity, token) + sessionQuery(session) +
            mapOf("RID" to rid.toString(), "AID" to aid.toString())
        call(HttpMethod.Post, "bc/bind", query, form)
    }

    private fun pairingForm(identity: ScreenIdentity) = mapOf(
        "access_type" to "permanent",
        "app" to APP,
        "screen_id" to identity.screenId,
        "screen_name" to screenName,
        "device_id" to identity.deviceId,
    )

    private fun bindQuery(identity: ScreenIdentity, token: LoungeToken) = mapOf(
        "device" to "LOUNGE_SCREEN",
        "id" to identity.deviceId,
        "name" to screenName,
        "app" to APP,
        "theme" to THEME,
        "capabilities" to CAPABILITIES,
        "mdxVersion" to MDX_VERSION,
        "loungeIdToken" to token.token,
        "VER" to "8",
        "v" to "2",
        "t" to "1",
    )

    private fun sessionQuery(session: BindSession) = mapOf("SID" to session.sid, "gsessionid" to session.gsessionid)

    private suspend fun call(
        method: HttpMethod,
        path: String,
        query: Map<String, String> = emptyMap(),
        form: Map<String, String>? = null,
    ): String = client.prepareRequest { request(method, path, query, form) }.execute { response ->
        if (!response.status.isSuccess()) throw LoungeHttpException(response.status.value)
        response.readLimited()
    }

    private fun HttpRequestBuilder.request(
        method: HttpMethod,
        path: String,
        query: Map<String, String>,
        form: Map<String, String>?,
    ) {
        this.method = method
        url.takeFrom("$BASE$path")
        query.forEach { (k, v) -> url.parameters.append(k, v) }
        if (form != null) setBody(FormDataContent(parameters { form.forEach { (k, v) -> append(k, v) } }))
    }

    private suspend fun HttpResponse.readLimited(): String {
        val channel = bodyAsChannel()
        val out = Buffer()
        val chunk = ByteArray(CHUNK)
        while (true) {
            val read = channel.readAvailable(chunk, 0, chunk.size)
            if (read == -1) break
            out.write(chunk, 0, read)
            if (out.size > MAX_BODY) throw LoungeProtocolException("Response too large")
        }
        return out.readByteArray().decodeToString()
    }

    companion object {
        const val HOST: String = "www.youtube.com"
        const val PATH_PREFIX: String = "/api/lounge/"
        const val BASE: String = "https://$HOST$PATH_PREFIX"

        // Constants from the recorded fixtures (§3.10, lounge/README.md); not settings, not remote config.
        const val APP: String = "lb-v4"
        const val THEME: String = "cl"
        const val CAPABILITIES: String = "dsp"
        const val MDX_VERSION: String = "2"
        private const val MAX_BODY = 256 * 1024
        private const val CHUNK = 8 * 1024
        private val POLL_SOCKET_TIMEOUT = 90.seconds
    }
}
