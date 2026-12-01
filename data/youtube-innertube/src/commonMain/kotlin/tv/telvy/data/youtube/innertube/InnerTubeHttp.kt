package tv.telvy.data.youtube.innertube

import io.ktor.client.HttpClient
import io.ktor.client.plugins.retry
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.Url
import io.ktor.http.content.TextContent
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.util.AttributeKey
import io.ktor.utils.io.readAvailable
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import tv.telvy.core.network.retryNonIdempotent
import tv.telvy.data.auth.AuthAccountKey

/** Status of an exchange; [body] is read (size-capped) only for 2xx responses of InnerTube calls. */
internal class HttpReply(val status: Int, val body: String?)

/**
 * The module's only request helper and the only place that sets the auth account attribute (AC-3). It never sets
 * credentials itself: the GoogleAuth plugin of [client] adds `Authorization` for [AuthAccountKey].
 */
internal class InnerTubeHttp(private val client: HttpClient, private val maxResponseBytes: Long) {
    /**
     * `POST {BASE_URL}{endpoint}?prettyPrint=false`; read endpoints may be retried by the core-network policy.
     * `player` goes out as [TvClient.Player] (its User-Agent must match the body's client identity).
     */
    suspend fun post(endpoint: Endpoint, accountId: String, json: String): HttpReply = client.prepareRequest {
        method = HttpMethod.Post
        url(TvClient.BASE_URL + endpoint.path)
        parameter("prettyPrint", "false")
        asAccount(accountId)
        if (endpoint == Endpoint.Player) headers[HttpHeaders.UserAgent] = TvClient.Player.USER_AGENT
        if (endpoint.isRead) retryNonIdempotent()
        setBody(TextContent(json, ContentType.Application.Json))
    }.execute { response ->
        val status = response.status
        HttpReply(status.value, if (status.isSuccess()) readLimited(response) else null)
    }

    /**
     * Playback-stats GET. Never retried automatically (also not on IOException or 5xx, although GET is idempotent):
     * a repeated ping would count watch time twice. The body is not read.
     */
    suspend fun ping(url: Url, accountId: String): HttpReply = client.prepareRequest {
        method = HttpMethod.Get
        url(url)
        asAccount(accountId)
        attributes.put(StatsPing, Unit)
        retry { noRetry() }
    }.execute { response -> HttpReply(response.status.value, null) }

    private fun HttpRequestBuilder.asAccount(accountId: String) {
        attributes.put(AuthAccountKey, accountId)
    }

    private suspend fun readLimited(response: HttpResponse): String {
        val declared = response.contentLength()
        if (declared != null && declared > maxResponseBytes) throw ResponseTooLargeException()
        val channel = response.bodyAsChannel()
        val out = Buffer()
        val chunk = ByteArray(CHUNK_BYTES)
        while (true) {
            val read = channel.readAvailable(chunk, 0, chunk.size)
            if (read == -1) break
            out.write(chunk, 0, read)
            // Aborts the read (and with it the response) as soon as the cap is exceeded.
            if (out.size > maxResponseBytes) throw ResponseTooLargeException()
        }
        return out.readByteArray().decodeToString()
    }

    private companion object {
        const val CHUNK_BYTES = 16 * 1024
    }
}

/** Marks playback-stats pings: their URLs carry `cpn` and tracking parameters, so the HTTP logger skips them. */
internal val StatsPing: AttributeKey<Unit> = AttributeKey("TelvyStatsPing")

/** Response body above `InnerTubeConfig.maxResponseBytes`; mapped to `AppError.Parsing`. */
internal class ResponseTooLargeException : IllegalStateException("Response body too large")

internal enum class Endpoint(val path: String, val isRead: Boolean) {
    Browse("browse", isRead = true),
    Next("next", isRead = true),
    Player("player", isRead = true),
    AddToPlaylistTargets("playlist/get_add_to_playlist", isRead = true),
    EditPlaylist("browse/edit_playlist", isRead = false),
    Like("like/like", isRead = false),
    Dislike("like/dislike", isRead = false),
    RemoveLike("like/removelike", isRead = false),
    Subscribe("subscription/subscribe", isRead = false),
    Unsubscribe("subscription/unsubscribe", isRead = false),
    Feedback("feedback", isRead = false),
}
