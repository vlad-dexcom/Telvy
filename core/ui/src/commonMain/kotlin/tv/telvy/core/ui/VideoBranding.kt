package tv.telvy.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import tv.telvy.core.model.ImageUrlPolicy
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.VideoId

/** UI-level branding (third-party §3.6.3); null fields keep the YouTube value. */
public data class VideoBranding(val title: String?, val thumbnail: Thumbnail?)

public fun interface VideoBrandingProvider {
    /** Main-safe; returns quickly from cache. Never throws. */
    public suspend fun branding(videoId: VideoId): VideoBranding?

    public companion object {
        public val None: VideoBrandingProvider = VideoBrandingProvider { null }
    }
}

/** Provided by `:app:shared` over DeArrow; [VideoBrandingProvider.None] by default. */
public val LocalVideoBranding: ProvidableCompositionLocal<VideoBrandingProvider> =
    staticCompositionLocalOf { VideoBrandingProvider.None }

/**
 * Fail-closed policy for rendered DeArrow frames (third-party §3.5.2): `https`, host exactly `dearrow-thumb.ajay.app`,
 * no user info, the default port and the path exactly `/api/v1/getThumbnail`.
 */
public object DeArrowThumbnailPolicy : ImageUrlPolicy {
    private const val PREFIX = "https://"
    private const val HOST = "dearrow-thumb.ajay.app"
    private const val PATH = "/api/v1/getThumbnail"
    private const val AUTHORITY_END = "/?#"

    override fun isAllowed(url: String): Boolean {
        if (!url.startsWith(PREFIX) || url.any(::isForbidden)) return false
        val rest = url.substring(PREFIX.length)
        val authorityEnd = rest.indexOfFirst { it in AUTHORITY_END }.let { if (it < 0) rest.length else it }
        val authority = rest.substring(0, authorityEnd)
        val path = rest.substring(authorityEnd).substringBefore('?').substringBefore('#')
        val hostOk = authority == HOST || authority == "$HOST:443"
        return hostOk && path == PATH
    }

    private fun isForbidden(c: Char): Boolean = c.isWhitespace() || c.isISOControl() || c == '\\'
}

/** Branding of [videoId] from [LocalVideoBranding]: null until it arrives (the YouTube values are shown meanwhile). */
@Composable
internal fun rememberVideoBranding(videoId: VideoId): State<VideoBranding?> {
    val provider = LocalVideoBranding.current
    return produceState<VideoBranding?>(initialValue = null, videoId, provider) { value = provider.branding(videoId) }
}
