package tv.telvy.core.model

/** Decides whether an image URL may be fetched. Fail-closed. */
public fun interface ImageUrlPolicy {
    public fun isAllowed(url: String): Boolean
}

/**
 * YouTube image hosts only: `https`, no user info, default port, and a host that is `ytimg.com` or `ggpht.com`
 * (exact or any subdomain), or one of the `googleusercontent.com` image hosts YouTube uses (`yt<N>`/`lh<N>`).
 * Other `*.googleusercontent.com` hosts are rejected: that domain also serves arbitrary user content.
 * Lives in `:core:model` so data mappers can check URLs too (progressive-seek §3.9: storyboard sprites).
 */
public object YouTubeImagePolicy : ImageUrlPolicy {
    private const val SCHEME = "https://"
    private val wildcardDomains = listOf("ytimg.com", "ggpht.com")
    private val googleUserContentHost = Regex("""(yt|lh)[0-9]\.googleusercontent\.com""")
    private val hostChars = Regex("""[a-z0-9.-]+""")

    override fun isAllowed(url: String): Boolean {
        val host = hostOf(url) ?: return false
        return wildcardDomains.any { host == it || host.endsWith(".$it") } || googleUserContentHost.matches(host)
    }

    /** Lower-case host of a well-formed `https` URL without user info and with the default port, else null. */
    private fun hostOf(url: String): String? {
        val wellFormed = url.startsWith(SCHEME, ignoreCase = true) &&
            url.none { it.isWhitespace() || it.isISOControl() || it == '\\' }
        val authority = url.takeIf { wellFormed }?.substring(SCHEME.length)
            ?.substringBefore('/')?.substringBefore('?')?.substringBefore('#')
            ?.takeIf { '@' !in it }
        val port = authority?.substringAfter(':', missingDelimiterValue = "443")
        return authority?.takeIf { port == "443" }?.substringBefore(':')?.lowercase()?.takeIf(hostChars::matches)
    }
}
