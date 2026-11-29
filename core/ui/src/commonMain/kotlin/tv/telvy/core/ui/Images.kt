package tv.telvy.core.ui

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.intercept.Interceptor
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.serviceLoaderEnabled
import io.ktor.client.HttpClient
import tv.telvy.core.model.Thumbnail

/** Decides whether an image URL may be fetched. Fail-closed. */
public fun interface ImageUrlPolicy {
    public fun isAllowed(url: String): Boolean
}

/**
 * YouTube image hosts only: `https`, no user info, default port, and a host that is `ytimg.com` or `ggpht.com`
 * (exact or any subdomain), or one of the `googleusercontent.com` image hosts YouTube uses (`yt<N>`/`lh<N>`).
 * Other `*.googleusercontent.com` hosts are rejected: that domain also serves arbitrary user content.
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

/** Bytes per MiB. */
private const val Mib = 1024L * 1024L
private const val DiskCacheBytes = 128 * Mib
private const val MemoryCachePercent = 0.2

/**
 * Coil ImageLoader for the whole app (installed by :app:shared via setSingletonImageLoaderFactory).
 * [httpClient] must be a plain core:network client (HTTPS-only, no auth plugin, no cookies).
 * Requests rejected by [policy] fail before any network I/O. Memory cache 20 % of the app heap;
 * disk cache [diskCacheDir] (Android: cacheDir/images, Desktop: AppDirectories.cacheDir/images) capped at 128 MiB,
 * or none if null. Bitmap decoders only (no SVG/GIF/video-frame decoders).
 */
public fun createTelvyImageLoader(
    context: PlatformContext,
    httpClient: HttpClient,
    diskCacheDir: okio.Path?,
    policy: ImageUrlPolicy = YouTubeImagePolicy,
): ImageLoader = ImageLoader.Builder(context)
    // No ServiceLoader discovery: only the components added here (and Coil's built-in bitmap decoder) are used.
    .serviceLoaderEnabled(false)
    .components {
        add(UrlPolicyInterceptor(policy))
        add(KtorNetworkFetcherFactory(httpClient = { httpClient }))
    }
    .memoryCache { MemoryCache.Builder().maxSizePercent(context, MemoryCachePercent).build() }
    .diskCache {
        diskCacheDir?.let { DiskCache.Builder().directory(it).maxSizeBytes(DiskCacheBytes).build() }
    }
    .build()

/** Image request rejected by an [ImageUrlPolicy]; the URL is not part of the message (it may be logged). */
public class ImageUrlRejectedException internal constructor() : IllegalArgumentException("Image URL not allowed")

/** Fails every request whose data is not a String/Uri URL allowed by [policy], before cache or network access. */
internal class UrlPolicyInterceptor(private val policy: ImageUrlPolicy) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val url = when (val data = chain.request.data) {
            is String -> data
            is coil3.Uri -> data.toString()
            else -> null
        }
        return if (url != null && policy.isAllowed(url)) {
            chain.proceed()
        } else {
            ErrorResult(image = null, request = chain.request, throwable = ImageUrlRejectedException())
        }
    }
}

/** Smallest thumbnail with width ≥ [widthPx] (else the largest). Ignores entries [YouTubeImagePolicy] rejects. */
public fun List<Thumbnail>.bestFor(widthPx: Int): Thumbnail? {
    val allowed = filter { YouTubeImagePolicy.isAllowed(it.url) }
    return allowed.filter { it.width >= widthPx }.minByOrNull { it.width } ?: allowed.maxByOrNull { it.width }
}
