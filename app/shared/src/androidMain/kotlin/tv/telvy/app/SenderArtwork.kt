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
@Suppress("RedundantSuspendModifier") // withContext; a false positive of the per-source-set analysis.
internal suspend fun cachedThumbnail(
    imageLoader: ImageLoader?,
    thumbnails: List<Thumbnail>,
    io: CoroutineDispatcher,
): Bitmap? {
    val urls = thumbnails.sortedByDescending { it.width }.map { it.url }.distinct()
    if (imageLoader == null || urls.isEmpty()) return null
    return imageLoader.fromMemory(urls) ?: withContext(io) { imageLoader.fromDisk(urls) }
}

private fun ImageLoader.fromMemory(urls: List<String>): Bitmap? {
    val cache = memoryCache ?: return null
    return cache.keys.filter { it.key in urls }
        .sortedBy { urls.indexOf(it.key) }
        .firstNotNullOfOrNull { cache[it]?.image?.toBitmap() }
}

private fun ImageLoader.fromDisk(urls: List<String>): Bitmap? {
    val disk = diskCache ?: return null
    return urls.firstNotNullOfOrNull { url ->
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

private fun decodeDownsampled(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= MaxWidthPx) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}

private const val MaxWidthPx = 480
private const val TAG = "RemoteSender"
