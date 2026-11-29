package tv.telvy.data.auth

import io.ktor.http.URLProtocol
import io.ktor.http.Url

/**
 * §3.3 allow-list: https, port 443, host ends with ".youtube.com" or ".googleapis.com" (case-insensitive,
 * trailing dot ignored, IP literals and look-alikes rejected).
 */
public object GoogleAuthHosts {
    private const val HTTPS_PORT = 443
    private val allowedSuffixes = listOf(".youtube.com", ".googleapis.com")

    // DNS name with an alphabetic TLD: IPv4/IPv6 literals and odd characters never match.
    private val hostName = Regex("""^(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+[a-z]{2,63}$""")

    public fun isAllowed(url: Url): Boolean {
        val host = url.host.lowercase().removeSuffix(".")
        return url.protocol == URLProtocol.HTTPS &&
            url.port == HTTPS_PORT &&
            url.user == null &&
            url.password == null &&
            hostName.matches(host) &&
            allowedSuffixes.any { host.endsWith(it) && host.length > it.length }
    }
}
