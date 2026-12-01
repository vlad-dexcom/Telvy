package tv.telvy.feature.home

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.Uri
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import coil3.size.Dimension
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Bitmap
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.Video
import java.util.Collections

/** One request seen by [FakeImages]: the URL and the requested size (px, or null when undefined). */
internal data class ImageRequestRecord(val url: String, val width: Int?, val height: Int?)

/**
 * Test image loader (tv-home-hero §4.0): a recording fake fetcher that answers every URL with a solid-colour bitmap
 * ([colorOf]) and never touches the network. A URL can be held on [gates] (to test cancellation) or fail ([failing]).
 * Runs unconfined, so loads complete within the composition's own frames.
 */
internal class FakeImages {
    val requests: MutableList<ImageRequestRecord> = Collections.synchronizedList(mutableListOf())
    val cancelled: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
    val failing = mutableSetOf<String>()
    var colorOf: (String) -> Color = { Color.White }

    val urls: List<String> get() = synchronized(requests) { requests.map { it.url } }

    val loader: ImageLoader = ImageLoader.Builder(PlatformContext.INSTANCE)
        .components { add(Factory()) }
        .memoryCache(null)
        .diskCache(null)
        // Loads complete inside the composition's frames (deterministic tests); no production code path.
        .coroutineContext(@Suppress("InjectDispatcher") Dispatchers.Unconfined)
        .build()

    private inner class Factory : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher = Fetcher {
            val url = data.toString()
            val size = options.size
            requests += ImageRequestRecord(url, size.width.px(), size.height.px())
            try {
                gates[url]?.await()
            } catch (e: CancellationException) {
                cancelled += url
                throw e
            }
            if (url in failing) error("fake failure")
            fetch(url)
        }
    }

    private fun fetch(url: String): FetchResult {
        val bitmap = Bitmap().apply {
            allocN32Pixels(ImageWidth, ImageHeight)
            erase(colorOf(url).toArgb())
        }
        return ImageFetchResult(bitmap.asImage(), isSampled = false, dataSource = DataSource.NETWORK)
    }

    private fun Dimension.px(): Int? = (this as? Dimension.Pixels)?.px

    private companion object {
        const val ImageWidth = 64
        const val ImageHeight = 36
    }
}

/** YouTube-style thumbnails of [id]: a 320 and a 1280 px wide one (both allowed by YouTubeImagePolicy). */
internal fun thumbnails(id: String): List<Thumbnail> = listOf(
    Thumbnail("https://i.ytimg.com/vi/$id/mqdefault.jpg", 320, 180),
    Thumbnail("https://i.ytimg.com/vi/$id/maxresdefault.jpg", 1280, 720),
)

internal fun Video.withThumbnails(): Video = copy(thumbnails = thumbnails(id.value))

internal fun Video.maxres(): String = "https://i.ytimg.com/vi/${id.value}/maxresdefault.jpg"
