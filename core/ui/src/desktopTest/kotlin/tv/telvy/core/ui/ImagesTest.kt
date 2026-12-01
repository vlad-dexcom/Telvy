package tv.telvy.core.ui

import coil3.PlatformContext
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.YouTubeImagePolicy
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ImagesTest {
    private val dir = Files.createTempDirectory("telvy-images").toFile()
    private val requests = mutableListOf<io.ktor.client.request.HttpRequestData>()
    private val png: ByteArray = ByteArrayOutputStream().also {
        ImageIO.write(BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", it)
    }.toByteArray()

    private val client = createHttpClient(
        MockEngine { request ->
            requests += request
            val redirect = request.url.parameters["redirect"]
            if (redirect != null) {
                respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, redirect))
            } else {
                respond(png, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
            }
        },
        NetworkConfig(userAgent = "Telvy/test"),
    )

    private val loader = createTelvyImageLoader(PlatformContext.INSTANCE, client, dir.toOkioPath())

    @AfterTest
    fun tearDown() {
        loader.shutdown()
        client.close()
        dir.deleteRecursively()
    }

    private fun execute(url: String) = runBlocking {
        loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(url).build())
    }

    /** AC-4: allowed YouTube image hosts. */
    @Test
    fun ac4AllowsYouTubeImageHosts() {
        listOf(
            "https://i.ytimg.com/vi/aaaaaaaaaaa/hqdefault.jpg",
            "https://i9.ytimg.com/vi/aaaaaaaaaaa/mq1.jpg",
            "https://yt3.ggpht.com/abc=s88",
            "https://lh3.googleusercontent.com/abc",
            "https://yt3.googleusercontent.com/abc=w1060",
            "HTTPS://I.YTIMG.COM/vi/x.jpg",
            "https://i.ytimg.com:443/vi/x.jpg",
        ).forEach { assertTrue(YouTubeImagePolicy.isAllowed(it), it) }
    }

    /** AC-4: everything else is rejected (fail-closed), incl. other googleusercontent.com hosts. */
    @Test
    fun ac4RejectsOtherUrls() {
        listOf(
            "http://i.ytimg.com/vi/x.jpg",
            "https://user@i.ytimg.com/vi/x.jpg",
            "https://user:pw@i.ytimg.com/vi/x.jpg",
            "https://evilytimg.com/x.jpg",
            "https://ytimg.com.evil.com/x.jpg",
            "https://i.ytimg.com.evil.com/x.jpg",
            "https://evil.com/i.ytimg.com/x.jpg",
            "https://evil.com#@i.ytimg.com",
            "https://i.ytimg.com:8443/x.jpg",
            "https://storage.googleusercontent.com/bucket/x.jpg",
            "https://attacker-dot-app.appspot.googleusercontent.com/x.jpg",
            "https://doc-0s-docs.googleusercontent.com/x",
            "data:image/png;base64,AAAA",
            "file:///etc/passwd",
            "/vi/x.jpg",
            "//i.ytimg.com/vi/x.jpg",
            "i.ytimg.com/vi/x.jpg",
            "",
            "https://i.ytimg.com\\@evil.com/x.jpg",
            "https://i.ytimg.com /x.jpg",
        ).forEach { assertFalse(YouTubeImagePolicy.isAllowed(it), it) }
    }

    /** AC-4: a rejected URL fails before any request reaches the engine. */
    @Test
    fun ac4RejectedRequestNeverReachesTheNetwork() {
        listOf("https://evil.com/x.png", "http://i.ytimg.com/x.png", "data:image/png;base64,AAAA").forEach {
            val result = execute(it)
            assertIs<ErrorResult>(result, it)
            assertIs<ImageUrlRejectedException>(result.throwable)
        }
        assertEquals(emptyList(), requests)
    }

    /** AC-4: the allow-list applies to every redirect hop; a disallowed target is never requested. */
    @Test
    fun ac4RedirectToADisallowedHostFailsWithoutRequestingIt() {
        val result = execute("https://i.ytimg.com/vi/a/x.jpg?redirect=https://evil.com/x.png")
        assertIs<ErrorResult>(result)
        assertEquals(listOf("i.ytimg.com"), requests.map { it.url.host })
        val entries = dir.walkTopDown().filter { it.isFile && !it.name.startsWith("journal") }.toList()
        assertEquals(emptyList(), entries, "nothing is cached")
    }

    /** AC-4: a redirect between allowed hosts still loads. */
    @Test
    fun ac4RedirectToAnAllowedHostLoads() {
        val result = execute("https://i.ytimg.com/vi/a/x.jpg?redirect=https://yt3.ggpht.com/y.png")
        assertIs<SuccessResult>(result, (result as? ErrorResult)?.throwable?.toString())
        assertEquals(listOf("i.ytimg.com", "yt3.ggpht.com"), requests.map { it.url.host })
    }

    /** AC-5: an allowed image loads through the supplied client without credentials, into the bounded disk cache. */
    @Test
    fun ac5LoadsThroughTheSuppliedClientIntoTheDiskCache() {
        val result = execute("https://i.ytimg.com/vi/aaaaaaaaaaa/default.jpg")
        assertIs<SuccessResult>(result, (result as? ErrorResult)?.throwable?.toString())
        assertEquals(1, requests.size)
        val headers = requests.single().headers
        assertNull(headers[HttpHeaders.Authorization])
        assertNull(headers[HttpHeaders.Cookie])
        val diskCache = loader.diskCache!!
        assertEquals(dir.toOkioPath(), diskCache.directory)
        assertEquals(128L * 1024 * 1024, diskCache.maxSize)
        assertTrue(dir.walkTopDown().any { it.isFile && it.length() > 0 }, "the image is written to the cache dir")
    }

    /** AC-5: bestFor picks the smallest thumbnail ≥ width, else the largest, skipping disallowed URLs. */
    @Test
    fun ac5BestForPicksTheSmallestSufficientAllowedThumbnail() {
        val small = Thumbnail("https://i.ytimg.com/s.jpg", 120, 90)
        val medium = Thumbnail("https://i.ytimg.com/m.jpg", 320, 180)
        val large = Thumbnail("https://i.ytimg.com/l.jpg", 1280, 720)
        val evil = Thumbnail("https://evil.com/e.jpg", 400, 225)
        val all = listOf(large, evil, small, medium)
        assertEquals(medium, all.bestFor(300))
        assertEquals(medium, all.bestFor(320))
        assertEquals(large, all.bestFor(400))
        assertEquals(large, all.bestFor(4000))
        assertEquals(small, all.bestFor(0))
        assertNull(listOf(evil).bestFor(100))
        assertNull(emptyList<Thumbnail>().bestFor(100))
    }
}
