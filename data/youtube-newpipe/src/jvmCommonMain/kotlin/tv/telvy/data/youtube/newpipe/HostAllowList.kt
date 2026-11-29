package tv.telvy.data.youtube.newpipe

import io.ktor.http.Url

/**
 * Hosts NewPipe may contact (§7 decision 3), fail-closed: anything else is rejected before it reaches the network.
 * `*.google.com` is not needed by NewPipeExtractor v0.27.1 (verified against all requests of the recorded fixtures and
 * the live smoke test) and is therefore not allowed.
 */
internal object HostAllowList {
    private val exactHosts = setOf("youtube.com", "youtube-nocookie.com")
    private val suffixes = listOf(".youtube.com", ".youtube-nocookie.com", ".googleapis.com", ".googlevideo.com")

    fun isAllowed(host: String): Boolean {
        val normalized = host.lowercase().trimEnd('.')
        if (normalized.isEmpty()) return false
        return normalized in exactHosts || suffixes.any { normalized.endsWith(it) && normalized.length > it.length }
    }

    fun isAllowed(url: Url): Boolean = isAllowed(url.host)
}

/**
 * A request to a host outside [HostAllowList]; mapped to `AppError.Security`. Not an `IOException`, so the client's
 * retry policy never repeats a blocked request.
 */
internal class HostNotAllowedException(host: String) : SecurityException("Host not allowed: $host")
