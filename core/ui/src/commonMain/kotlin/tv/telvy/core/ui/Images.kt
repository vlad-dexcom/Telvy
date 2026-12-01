package tv.telvy.core.ui

import coil3.Extras
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.getExtra
import coil3.intercept.Interceptor
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.serviceLoaderEnabled
import coil3.size.Dimension
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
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
 * Requests rejected by [policy] fail before any network I/O, and so does every redirect hop to a URL the policy
 * rejects (the policy is checked on each request the client sends, not only on the first URL). Memory cache 20 %
 * of the app heap; disk cache [diskCacheDir] (Android: cacheDir/images, Desktop: AppDirectories.cacheDir/images)
 * capped at 128 MiB, or none if null. Bitmap decoders only (no SVG/GIF/video-frame decoders).
 * [ThumbnailSizeInterceptor] runs first, so the policy checks the thumbnail URL it picks.
 */
public fun createTelvyImageLoader(
    context: PlatformContext,
    httpClient: HttpClient,
    diskCacheDir: okio.Path?,
    policy: ImageUrlPolicy = YouTubeImagePolicy,
): ImageLoader {
    val client = httpClient.withPolicyOnEveryHop(policy)
    return ImageLoader.Builder(context)
        // No ServiceLoader discovery: only the components added here (and Coil's built-in bitmap decoder) are used.
        .serviceLoaderEnabled(false)
        .components {
            add(ThumbnailSizeInterceptor)
            add(UrlPolicyInterceptor(policy))
            add(KtorNetworkFetcherFactory(httpClient = { client }))
        }
        .memoryCache { MemoryCache.Builder().maxSizePercent(context, MemoryCachePercent).build() }
        .diskCache {
            diskCacheDir?.let { DiskCache.Builder().directory(it).maxSizeBytes(DiskCacheBytes).build() }
        }
        .build()
}

/**
 * A client sharing [this] client's engine and configuration whose `HttpSend` interceptor rejects every outgoing
 * request (initial and each redirect hop, since HttpRedirect re-sends through the interceptors registered after it)
 * whose URL [policy] rejects. The exception is not an IOException, so it is never retried.
 */
internal fun HttpClient.withPolicyOnEveryHop(policy: ImageUrlPolicy): HttpClient = config { }.also { client ->
    client.plugin(HttpSend).intercept { request ->
        if (!policy.isAllowed(request.url.buildString())) throw ImageUrlRejectedException()
        execute(request)
    }
}

/** Thumbnails of a [TelvyImage] request, from which [ThumbnailSizeInterceptor] picks the URL. */
internal val ThumbnailsExtra: Extras.Key<List<Thumbnail>> = Extras.Key(default = emptyList())

/**
 * Replaces the request data with [bestFor] the resolved target width when the request carries [ThumbnailsExtra]
 * (tv-performance AC-30): the width comes from Coil's size resolution in the layout phase, so [TelvyImage] needs no
 * `BoxWithConstraints` subcomposition. An undefined width picks like `bestFor(0)`, as an unbounded width did before.
 */
internal object ThumbnailSizeInterceptor : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val thumbnails = chain.request.getExtra(ThumbnailsExtra)
        val width = (chain.size.width as? Dimension.Pixels)?.px ?: 0
        val url = thumbnails.takeIf { it.isNotEmpty() }?.bestFor(width)?.url
        return if (url == null || url == chain.request.data) {
            chain.proceed()
        } else {
            chain.withRequest(chain.request.newBuilder().data(url).build()).proceed()
        }
    }
}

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

/**
 * Smallest thumbnail with width ≥ [widthPx] (else the largest). Ignores entries that neither [YouTubeImagePolicy] nor
 * [DeArrowThumbnailPolicy] allows (the image loader's policy still decides whether a DeArrow URL is fetched).
 */
public fun List<Thumbnail>.bestFor(widthPx: Int): Thumbnail? {
    val allowed = filter { YouTubeImagePolicy.isAllowed(it.url) || DeArrowThumbnailPolicy.isAllowed(it.url) }
    return allowed.filter { it.width >= widthPx }.minByOrNull { it.width } ?: allowed.maxByOrNull { it.width }
}
