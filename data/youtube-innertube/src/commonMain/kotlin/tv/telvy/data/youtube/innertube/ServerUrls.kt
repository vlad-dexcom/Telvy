package tv.telvy.data.youtube.innertube

import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.Url

/**
 * §3.3 "Server-provided URLs": https, host exactly `s.youtube.com` or `www.youtube.com`, default port, no user-info.
 * A narrower layer on top of the GoogleAuth allow-list, so a manipulated response cannot steer the authenticated
 * client to another `*.youtube.com` / `*.googleapis.com` service.
 */
internal object ServerUrls {
    private val allowedHosts = setOf(TvClient.STATS_HOST, TvClient.API_HOST)
    private const val HTTPS_PORT = 443

    /** Throws [UnsafeServerUrlException] (→ `AppError.Security`) for anything else. */
    fun validate(raw: String): Url {
        val url = try {
            URLBuilder(raw).build()
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            throw UnsafeServerUrlException(e)
        }
        val rawLower = raw.lowercase()
        val ok = rawLower.startsWith("https://") &&
            url.protocol == URLProtocol.HTTPS &&
            url.host.lowercase() in allowedHosts &&
            (url.specifiedPort == 0 || url.specifiedPort == HTTPS_PORT) &&
            url.user == null &&
            url.password == null &&
            // Defence in depth against parser differences: no '@' anywhere in the authority.
            '@' !in rawLower.removePrefix("https://").substringBefore('/')
        if (!ok) throw UnsafeServerUrlException()
        return url
    }
}

internal class UnsafeServerUrlException(cause: Throwable? = null) : IllegalArgumentException("Unsafe URL", cause)
