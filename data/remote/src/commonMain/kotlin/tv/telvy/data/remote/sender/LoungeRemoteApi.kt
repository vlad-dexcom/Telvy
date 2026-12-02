package tv.telvy.data.remote.sender

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpMethod
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import io.ktor.http.takeFrom
import io.ktor.utils.io.readAvailable
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import tv.telvy.data.remote.BindSession
import tv.telvy.data.remote.LoungeApi
import tv.telvy.data.remote.LoungeFraming
import tv.telvy.data.remote.LoungeHttpException
import tv.telvy.data.remote.LoungeMessage
import tv.telvy.data.remote.LoungeProtocolException
import tv.telvy.data.remote.LoungeToken
import tv.telvy.data.remote.OutgoingMessage
import tv.telvy.data.remote.Validation
import tv.telvy.data.remote.sanitizeDeviceName
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** A screen returned by `pairing/get_screen` after V1/V9. Never logged. */
internal class PairedScreen(val screenId: String, val token: LoungeToken, val name: String) {
    override fun toString(): String = "PairedScreen(***)"
}

/** The phone's identity in one TV's lounge: a per-screen random device ID and the fixed sender name (§3.3). */
internal class SenderIdentity(val deviceId: String, val name: String) {
    override fun toString(): String = "SenderIdentity(***)"
}

@Serializable
private class GetScreenResponse(val screen: ScreenJson? = null)

@Serializable
private class ScreenJson(
    val screenId: String? = null,
    val loungeToken: String? = null,
    val name: String? = null,
    val expiration: Long? = null,
)

@Serializable
private class TokenBatchResponse(val screens: List<ScreenJson> = emptyList())

@Serializable
private class AvailabilityResponse(val screens: List<AvailabilityJson> = emptyList())

@Serializable
private class AvailabilityJson(val status: String? = null)

/**
 * The remote side of the Lounge (remote-sender §3.3): pairing by code, token refresh, screen presence and the bind
 * channel as `device=REMOTE_CONTROL`. Uses the sender's Lounge [HttpClient] (`createLoungeHttpClient`: HTTPS only,
 * `www.youtube.com/api/lounge/` host guard, no `GoogleAuth`, no cookies, logging off). Never sends `ctt`,
 * `deviceContext`, `magnaKey`, `os_name` or any account data.
 */
@Suppress("TooManyFunctions")
internal class LoungeRemoteApi(private val client: HttpClient) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Path C/D. Null when the code is unknown or expired (`404` or an empty answer). */
    @Suppress("ReturnCount", "ThrowsCount")
    suspend fun getScreen(pairingCode: String): PairedScreen? {
        val body = try {
            call(HttpMethod.Post, "pairing/get_screen", form = mapOf("pairing_code" to pairingCode))
        } catch (e: LoungeHttpException) {
            if (e.status == NOT_FOUND) return null
            throw e
        }
        if (body.isBlank()) return null
        val screen = decode<GetScreenResponse>(body)?.screen ?: throw LoungeProtocolException("Invalid screen")
        val screenId = screen.screenId?.takeIf(Validation::isScreenId)
        val token = screen.loungeToken?.takeIf(Validation::isLoungeToken)
        val expiration = screen.expiration
        if (screenId == null || token == null || expiration == null) throw LoungeProtocolException("Invalid screen")
        val name = sanitizeDeviceName(screen.name.orEmpty())
        return PairedScreen(screenId, LoungeToken(token, Instant.fromEpochMilliseconds(expiration)), name)
    }

    /** Path R. Null when the batch has no valid token for [screenId] (the link was revoked, §3.3). */
    @Suppress("ReturnCount")
    suspend fun loungeToken(screenId: String): LoungeToken? {
        val body = call(HttpMethod.Post, "pairing/get_lounge_token_batch", form = mapOf("screen_ids" to screenId))
        val batch = decode<TokenBatchResponse>(body) ?: throw LoungeProtocolException("Invalid token batch")
        val screen = batch.screens.firstOrNull { it.screenId == screenId } ?: return null
        val token = screen.loungeToken?.takeIf(Validation::isLoungeToken) ?: return null
        val expiration = screen.expiration ?: return null
        return LoungeToken(token, Instant.fromEpochMilliseconds(expiration))
    }

    /** `get_screen_availability`: true only for `online`; anything else is offline. */
    suspend fun isScreenOnline(token: LoungeToken): Boolean {
        val body = call(HttpMethod.Post, "pairing/get_screen_availability", form = mapOf("lounge_token" to token.token))
        return decode<AvailabilityResponse>(body)?.screens?.firstOrNull()?.status == "online"
    }

    /** `POST bc/bind` without SID: opens a session; the body holds the first chunks (`c`, `S`, `loungeStatus`, …). */
    suspend fun openBind(identity: SenderIdentity, token: LoungeToken, rid: Long): List<LoungeMessage> {
        val body = call(
            HttpMethod.Post,
            "bc/bind",
            query = mapOf(
                "RID" to rid.toString(),
                "VER" to VER,
                "CVER" to "1",
                "auth_failure_option" to "send_error",
            ) + bindQuery(identity, token),
            form = mapOf("count" to "0"),
        )
        return LoungeFraming.parseBody(body)
    }

    /** Long poll; [onChunk] is called for every chunk until the server ends the response. */
    suspend fun poll(
        identity: SenderIdentity,
        token: LoungeToken,
        session: BindSession,
        aid: Long,
        onChunk: suspend (List<LoungeMessage>) -> Unit,
    ) {
        val query = bindQuery(identity, token) + sessionQuery(session) + mapOf(
            "VER" to VER,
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
            val channel = response.bodyAsChannel()
            while (true) {
                val messages = LoungeFraming.readChunk(channel) ?: break
                onChunk(messages)
            }
        }
    }

    /** Outgoing `POST bc/bind` with `count`, `ofs` and `req<N>_*` fields (only §3.5 names reach this point). */
    @Suppress("LongParameterList")
    suspend fun send(
        identity: SenderIdentity,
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
        call(HttpMethod.Post, "bc/bind", commandQuery(identity, token, session, rid, aid), form)
    }

    /** `TYPE=terminate`: leaves the lounge (user disconnect). */
    suspend fun terminate(identity: SenderIdentity, token: LoungeToken, session: BindSession, rid: Long, aid: Long) {
        val form = mapOf(
            "TYPE" to "terminate",
            "clientDisconnectReason" to "MDX_SESSION_DISCONNECT_REASON_DISCONNECTED_BY_USER",
        )
        call(HttpMethod.Post, "bc/bind", commandQuery(identity, token, session, rid, aid), form)
    }

    private fun commandQuery(
        identity: SenderIdentity,
        token: LoungeToken,
        session: BindSession,
        rid: Long,
        aid: Long,
    ) = bindQuery(identity, token) + sessionQuery(session) +
        mapOf("VER" to VER, "RID" to rid.toString(), "AID" to aid.toString())

    private fun bindQuery(identity: SenderIdentity, token: LoungeToken) = mapOf(
        "device" to DEVICE,
        "id" to identity.deviceId,
        "name" to identity.name,
        "app" to APP,
        "mdx-version" to MDX_VERSION,
        "capabilities" to CAPABILITIES,
        "theme" to THEME,
        "loungeIdToken" to token.token,
        "v" to V,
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
        url.takeFrom("${LoungeApi.BASE}$path")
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

    private inline fun <reified T> decode(body: String): T? = try {
        json.decodeFromString<T>(body)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    companion object {
        // Constants of the PR-S1 recording (fixtures README "Sender side"); not settings, not remote config.
        const val DEVICE: String = "REMOTE_CONTROL"
        const val APP: String = "youtube-desktop"
        const val MDX_VERSION: String = "3"
        const val CAPABILITIES: String = "que,mus"
        const val THEME: String = "cl"
        const val VER: String = "8"
        const val V: String = "2"
        private const val NOT_FOUND = 404
        private const val MAX_BODY = 256 * 1024
        private const val CHUNK = 8 * 1024
        private val POLL_SOCKET_TIMEOUT = 90.seconds
    }
}
