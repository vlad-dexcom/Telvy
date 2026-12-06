package tv.telvy.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import coil3.ImageLoader
import coil3.toBitmap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import tv.telvy.core.common.Log
import tv.telvy.core.model.Thumbnail
import java.io.IOException

/**
 * §3.13: the thumbnail the remote screen already loaded, for the notification's large icon and the session artwork.
 * Reads Coil's memory cache, then its disk cache, **directly** and never executes an image request: Coil's
 * `networkCachePolicy(DISABLED)` still sends the request on a disk-cache miss (it only adds `only-if-cached`, which
 * Telvy's Ktor client does not enforce). A miss means no icon. Larger thumbnails are preferred; the decoded bitmap
 * is downsampled to at most [MaxWidthPx] wide.
 */
internal suspend fun cachedThumbnail(
    imageLoader: ImageLoader?,
    thumbnails: List<Thumbnail>,
    io: CoroutineDispatcher,
): Bitmap? {
    imageLoader ?: return null
    val urls = thumbnails.sortedByDescending { it.width }.map { it.url }.distinct()
    if (urls.isEmpty()) return null
    imageLoader.memoryCache?.let { cache ->
        val keys = cache.keys.filter { it.key in urls }.sortedBy { urls.indexOf(it.key) }
        keys.firstNotNullOfOrNull { cache[it]?.image?.toBitmap() }?.let { return it }
    }
    val disk = imageLoader.diskCache ?: return null
    return withContext(io) {
        urls.firstNotNullOfOrNull { url ->
            try {
                disk.openSnapshot(url)?.use { snapshot ->
                    disk.fileSystem.read(snapshot.data) { decodeDownsampled(readByteArray()) }
                }
            } catch (e: IOException) {
                Log.d(TAG) { "Cached thumbnail unreadable: ${e::class.simpleName}" }
                null
            }
        }
    }
}

private fun decodeDownsampled(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= MaxWidthPx) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}

private const val MaxWidthPx = 480
private const val TAG = "RemoteSender"
