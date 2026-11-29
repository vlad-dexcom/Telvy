package tv.telvy.core.network

import io.ktor.client.plugins.api.ClientPlugin
import io.ktor.client.plugins.api.SendingRequest
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.takeFrom
import kotlinx.io.IOException
import tv.telvy.core.common.Redactor

/** Thrown for any request (or redirect target) whose scheme is not https; the request never reaches the network. */
public class CleartextRequestException(url: String) : IOException("Cleartext request blocked: ${Redactor.redact(url)}")

/** Ktor plugin installed by both factories; rejects any request (incl. redirects) whose scheme is not https. */
public val HttpsOnly: ClientPlugin<Unit> = createClientPlugin("HttpsOnly") {
    onRequest { request, _ ->
        if (request.url.protocol != URLProtocol.HTTPS) throw CleartextRequestException(request.url.buildString())
    }
    // Runs for every attempt actually sent to the engine, including redirects and retries.
    on(SendingRequest) { request, _ ->
        if (request.url.protocol != URLProtocol.HTTPS) throw CleartextRequestException(request.url.buildString())
    }
    // A redirect that was not followed because it downgrades to http must fail rather than look like a response.
    onResponse { response ->
        if (response.status.value in REDIRECTS) {
            val location = response.headers[HttpHeaders.Location] ?: return@onResponse
            val target = URLBuilder(response.call.request.url).takeFrom(location).build()
            if (target.protocol != URLProtocol.HTTPS) throw CleartextRequestException(target.toString())
        }
    }
}

private val REDIRECTS = 300..399
