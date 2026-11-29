@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class) // Telvy pins one Media3 version

package tv.telvy.player.media3

import android.net.Uri
import androidx.core.net.toUri
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import tv.telvy.player.api.PlaybackItem
import tv.telvy.player.api.RequestHeaderPolicy

/** Test hook: every request hop (URL + headers actually sent), player-api AC-38 `RecordedRequest`. */
internal fun interface RequestRecorder {
    fun record(url: String, headers: Map<String, String>)
}

/**
 * The only transport for media, manifests, subtitles and artwork (spec §3.6):
 * 1. the URI must be `https` with a host and no user info;
 * 2. request headers are replaced by [RequestHeaderPolicy.headersFor] for the URL;
 * 3. 3xx responses (never followed by the media OkHttp client) are followed here, re-applying 1–2 per hop, at most
 *    [MAX_REDIRECTS] hops;
 * 4. each hop is reported to [recorder].
 */
// detekt's type resolution (Kotlin 2.0) cannot resolve the Media3 HttpDataSource types here and then reports the
// loop body as unreachable; the behaviour is covered by AC-7/AC-29.
@Suppress("UnreachableCode")
internal class StreamDataSource(
    upstream: HttpDataSource.Factory,
    private val item: () -> PlaybackItem?,
    private val recorder: RequestRecorder? = null,
) : DataSource {
    private val source: HttpDataSource = upstream.createDataSource()
    private var openedUri: Uri? = null

    override fun addTransferListener(transferListener: TransferListener) {
        source.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        var spec = dataSpec
        var hops = 0
        while (true) {
            requireAllowed(spec.uri, spec)
            val url = spec.uri.toString()
            val headers = item()?.let { RequestHeaderPolicy.headersFor(it, url) }.orEmpty()
            val request = spec.buildUpon().setHttpRequestHeaders(headers).build()
            recorder?.record(url, headers)
            try {
                val length = source.open(request)
                openedUri = spec.uri
                return length
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                if (e.responseCode !in REDIRECT_CODES) throw e
                if (++hops > MAX_REDIRECTS) throw rejected("Too many redirects", spec)
                val location = e.headerFields.entries
                    .firstOrNull { it.key.equals("Location", ignoreCase = true) }
                    ?.value?.firstOrNull()
                    ?: throw rejected("Redirect without Location", spec)
                spec = spec.buildUpon().setUri(resolve(spec.uri, location, spec)).build()
            }
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = source.read(buffer, offset, length)

    override fun getUri(): Uri? = openedUri

    override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders

    override fun close() {
        openedUri = null
        source.close()
    }

    private fun resolve(base: Uri, location: String, spec: DataSpec): Uri {
        val resolved = runCatching { java.net.URI(base.toString()).resolve(location.trim()) }.getOrNull()
            ?: throw rejected("Unparsable redirect location", spec)
        return resolved.toString().toUri()
    }

    private fun requireAllowed(uri: Uri, spec: DataSpec) {
        if (!"https".equals(uri.scheme, ignoreCase = true)) {
            throw HttpDataSource.CleartextNotPermittedException(java.io.IOException("Non-https request rejected"), spec)
        }
        if (uri.host.isNullOrEmpty() || uri.userInfo != null || uri.isOpaque) {
            throw rejected("Request without host or with user info rejected", spec)
        }
    }

    private fun rejected(message: String, spec: DataSpec): HttpDataSource.HttpDataSourceException =
        HttpDataSource.HttpDataSourceException(
            message,
            spec,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            HttpDataSource.HttpDataSourceException.TYPE_OPEN,
        )

    internal class Factory(
        private val upstream: HttpDataSource.Factory,
        private val item: () -> PlaybackItem?,
        private val recorder: RequestRecorder? = null,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = StreamDataSource(upstream, item, recorder)
    }

    internal companion object {
        const val MAX_REDIRECTS: Int = 5
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}
