package tv.telvy.data.youtube.newpipe

import io.ktor.client.HttpClient
import io.ktor.client.plugins.api.SendingRequest
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.charset
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.contentLength
import io.ktor.http.contentType
import io.ktor.util.AttributeKey
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.runBlocking
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import tv.telvy.core.common.Log
import tv.telvy.core.network.CleartextRequestException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException

/**
 * NewPipe [Downloader] on a Ktor [HttpClient] (§3.4). Runs each request with `runBlocking` on the extractor's thread;
 * interrupting that thread (coroutine cancellation via `runInterruptible`) aborts the in-flight call.
 *
 * Enforces https + [HostAllowList] before sending and on every redirect hop, caps response bodies at
 * [maxResponseBytes], never sends `Authorization`, and keeps no cookies: only `Cookie` headers NewPipe sets are sent.
 * The `User-Agent` is NewPipe's when it sets one, else [BrowserUserAgent], never the client's default.
 */
internal class KtorDownloader(httpClient: HttpClient, private val maxResponseBytes: Long) : Downloader() {
    /** The cookie-less client with the allow-list plugin; also used by [HttpStreamChecker]. */
    internal val client: HttpClient = httpClient.config { install(AllowListPlugin) }

    override fun execute(request: Request): Response {
        // A cancelled extraction (runInterruptible interrupts this thread) must not send further requests, even if
        // NewPipe swallowed the previous failure.
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Extraction cancelled")
        val url = parseUrl(request.url())
        checkAllowed(url)
        return try {
            runBlocking { send(request, url) }
        } catch (e: InterruptedException) {
            // runBlocking clears the interrupt flag; restore it so every later request of this extraction fails too.
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Extraction cancelled").apply { initCause(e) }
        }
    }

    private suspend fun send(request: Request, url: Url): Response {
        var contentType: ContentType? = null
        val statement = client.prepareRequest {
            url(url)
            method = HttpMethod.parse(request.httpMethod())
            attributes.put(UserAgentOverride, BrowserUserAgent)
            request.headers().forEach { (name, values) ->
                when {
                    name.equals(HttpHeaders.ContentType, ignoreCase = true) ->
                        contentType = values.lastOrNull()?.let(ContentType::parse)
                    name.equals(HttpHeaders.Authorization, ignoreCase = true) -> Unit
                    name.equals(HttpHeaders.ContentLength, ignoreCase = true) -> Unit
                    // NewPipe's clients (e.g. visionOS) need their own agent instead of the client's default.
                    name.equals(HttpHeaders.UserAgent, ignoreCase = true) ->
                        values.lastOrNull()?.let { attributes.put(UserAgentOverride, it) }
                    else -> values.forEach { headers.append(name, it) }
                }
            }
            request.dataToSend()?.let { body ->
                setBody(ByteArrayContent(body, contentType ?: ContentType.Application.OctetStream))
            }
        }
        return statement.execute { response -> toNewPipeResponse(request, response) }
    }

    private suspend fun toNewPipeResponse(request: Request, response: HttpResponse): Response {
        val status = response.status.value
        if (status == HTTP_TOO_MANY_REQUESTS) {
            throw ReCaptchaException("reCaptcha challenge requested (HTTP 429)", request.url())
        }
        val declared = response.contentLength()
        if (declared != null && declared > maxResponseBytes) throw ResponseTooLargeException(maxResponseBytes)
        val bytes = readLimited(response)
        val charset = response.contentType()?.charset() ?: Charsets.UTF_8
        val headers = response.headers.names().associateWith { response.headers.getAll(it).orEmpty() }
        return Response(
            status,
            response.status.description,
            headers,
            String(bytes, charset),
            response.call.request.url.toString(),
        )
    }

    private suspend fun readLimited(response: HttpResponse): ByteArray {
        val channel = response.bodyAsChannel()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val read = channel.readAvailable(buffer)
            if (read == -1) break
            out.write(buffer, 0, read)
            if (out.size() > maxResponseBytes) throw ResponseTooLargeException(maxResponseBytes)
        }
        return out.toByteArray()
    }

    private companion object {
        const val HTTP_TOO_MANY_REQUESTS = 429
        const val BUFFER_SIZE = 16 * 1024
    }
}

/** Response body above `NewPipeConfig.maxResponseBytes`; the download is aborted. */
internal class ResponseTooLargeException(limit: Long) : IOException("Response body exceeds $limit bytes")

private const val TAG = "YouTube"

internal fun parseUrl(raw: String): Url = try {
    Url(raw)
} catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
    throw IOException("Malformed request URL", e)
}

internal fun checkAllowed(url: Url) {
    if (url.protocol != URLProtocol.HTTPS) throw CleartextRequestException(url.toString())
    if (!HostAllowList.isAllowed(url)) {
        Log.w(TAG) { "Blocked request to a host outside the allow-list: ${url.host}" }
        throw HostNotAllowedException(url.host)
    }
}

/**
 * Sent when NewPipe sets no `User-Agent` (§3.4). NewPipe expects a desktop browser agent, like its own app sends:
 * with a non-browser agent such as `Telvy/<version>` the suggestion endpoint answers in ISO-8859-1 with every
 * non-Latin character as an HTML numeric entity (`котики` → `&#1082;&#1086;…`).
 */
internal const val BrowserUserAgent =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

internal val UserAgentOverride: AttributeKey<String> = AttributeKey<String>("TelvyNewPipeUserAgent")

// Installed after the client's own plugins: replaces the default User-Agent with NewPipe's (or the browser one), and
// re-checks every attempt actually sent, including redirect hops, against the allow-list.
private val AllowListPlugin = createClientPlugin("TelvyYouTubeHostAllowList") {
    onRequest { request, _ ->
        request.attributes.getOrNull(UserAgentOverride)?.let { request.headers[HttpHeaders.UserAgent] = it }
    }
    on(SendingRequest) { request, _ -> checkAllowed(request.url.build()) }
}
