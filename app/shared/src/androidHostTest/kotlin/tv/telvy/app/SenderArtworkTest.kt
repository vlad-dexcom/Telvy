package tv.telvy.app

import android.app.Application
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.request.ImageRequest
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toOkioPath
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.ui.createTelvyImageLoader
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * remote-sender §3.13 / AC-S56: the notification's large icon is the thumbnail the remote screen already loaded and
 * never causes a request. Telvy's real image loader with a MockEngine counts every request.
 */
@RunWith(RobolectricTestRunner::class)
class SenderArtworkTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val png: ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()
    private var requests = 0
    private val client = HttpClient(
        MockEngine {
            requests++
            respond(png, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
        },
    )
    private val loader: ImageLoader = createTelvyImageLoader(
        context = context,
        httpClient = client,
        diskCacheDir = Files.createTempDirectory("images").toFile().toOkioPath(),
    )
    private val thumbnails = listOf(
        Thumbnail(SMALL, 320, 180),
        Thumbnail(LARGE, 1280, 720),
    )

    @AfterTest
    fun tearDown() {
        loader.shutdown()
        client.close()
    }

    @Test
    fun senderAcS56MissShowsNoIconAndMakesNoRequest() = runTest {
        assertNull(cachedThumbnail(loader, thumbnails, StandardTestDispatcher(testScheduler)))
        assertEquals(0, requests)
    }

    @Test
    fun senderAcS56ThumbnailTheScreenLoadedIsReadFromTheCacheOnly() = runTest {
        // What TelvyImage on the remote screen does: a normal request (allowed to use the network).
        loader.execute(ImageRequest.Builder(context).data(SMALL).build())
        assertEquals(1, requests)
        loader.memoryCache?.clear()
        val bitmap = cachedThumbnail(loader, thumbnails, StandardTestDispatcher(testScheduler))
        assertNotNull(bitmap, "the smaller one from the disk cache")
        assertEquals(1, requests, "no request for the larger, never loaded thumbnail")
    }

    @Test
    fun senderAcS56DiskEntryIsDecoded() = runTest {
        val disk = assertNotNull(loader.diskCache)
        val editor = assertNotNull(disk.openEditor(LARGE))
        disk.fileSystem.write(editor.data) { write(png) }
        editor.commit()
        assertNotNull(cachedThumbnail(loader, thumbnails, StandardTestDispatcher(testScheduler)))
        assertEquals(0, requests)
    }

    private companion object {
        const val SMALL = "https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg"
        const val LARGE = "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg"
        const val WIDTH = 32
        const val HEIGHT = 18
    }
}
