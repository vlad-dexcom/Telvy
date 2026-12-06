@file:OptIn(ExperimentalTestApi::class, coil3.annotation.DelicateCoilApi::class)

package tv.telvy.core.ui

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.model.YouTubeImagePolicy
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

/** third-party §3.6.3: branding hook, `TelvyImage(fallback)` and `DeArrowThumbnailPolicy` (AC-27, AC-28). */
class VideoBrandingTest {
    private val previous = Locale.getDefault()
    private val requests: MutableList<HttpRequestData> = Collections.synchronizedList(mutableListOf())

    /** Snapshot of the requested hosts; iterating [requests] races Coil's fetcher threads without its lock. */
    private fun requestedHosts(): List<String> = synchronized(requests) { requests.map { it.url.host } }
    private val png: ByteArray = ByteArrayOutputStream().also {
        ImageIO.write(BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", it)
    }.toByteArray()
    private val thumbUrl = "https://dearrow-thumb.ajay.app/api/v1/getThumbnail?videoID=aaaaaaaaaaa&time=1" +
        "&redirectUrl=https%3A%2F%2Fi.ytimg.com%2Fvi%2Faaaaaaaaaaa%2Fhqdefault.jpg"

    /** DeArrow answers with [deArrowStatus] (204: no frame yet; 307: redirect to the `redirectUrl`/`to` parameter). */
    private var deArrowStatus = HttpStatusCode.NoContent
    private val client = createHttpClient(
        MockEngine { request ->
            requests += request
            when {
                request.url.host != "dearrow-thumb.ajay.app" ->
                    respond(png, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
                deArrowStatus == HttpStatusCode.TemporaryRedirect -> respond(
                    "",
                    deArrowStatus,
                    headersOf(
                        HttpHeaders.Location,
                        request.url.parameters["to"] ?: request.url.parameters["redirectUrl"]!!,
                    ),
                )
                else -> respond("", deArrowStatus)
            }
        },
        NetworkConfig(userAgent = "Telvy/test", maxRetries = 0),
    )
    private var thumbnailsOn = false
    private val loader = createTelvyImageLoader(PlatformContext.INSTANCE, client, diskCacheDir = null) { url ->
        YouTubeImagePolicy.isAllowed(url) || (thumbnailsOn && DeArrowThumbnailPolicy.isAllowed(url))
    }

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun tearDown() {
        Locale.setDefault(previous)
        loader.shutdown()
        client.close()
    }

    private fun video() = Video(
        id = VideoId("aaaaaaaaaaa"),
        title = "YouTube title",
        channel = ChannelRef(ChannelId("UC" + "c".repeat(22)), "Blender"),
        duration = 4.minutes,
        viewCount = null,
        publishedAt = Clock.System.now(),
        thumbnails = listOf(Thumbnail("https://i.ytimg.com/vi/aaaaaaaaaaa/hqdefault.jpg", 480, 360)),
        isLive = false,
    )

    private fun execute(url: String) = runBlocking {
        loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(url).build())
    }

    @Test
    fun ac28PolicyAllowsOnlyTheExactThumbnailEndpoint() {
        assertTrue(DeArrowThumbnailPolicy.isAllowed(thumbUrl))
        assertTrue(DeArrowThumbnailPolicy.isAllowed("https://dearrow-thumb.ajay.app:443/api/v1/getThumbnail?x=1"))
        listOf(
            "http://dearrow-thumb.ajay.app/api/v1/getThumbnail",
            "https://dearrow-thumb.ajay.app/api/v1/getThumbnail/",
            "https://dearrow-thumb.ajay.app/api/v1/other",
            "https://dearrow-thumb.ajay.app/",
            "https://sponsor.ajay.app/api/v1/getThumbnail",
            "https://dearrow-thumb.ajay.app.evil.com/api/v1/getThumbnail",
            "https://evil.com@dearrow-thumb.ajay.app/api/v1/getThumbnail",
            "https://dearrow-thumb.ajay.app:8443/api/v1/getThumbnail",
            "https://DEARROW-THUMB.ajay.app/api/v1/getThumbnail",
            "https://dearrow-thumb.ajay.app/api/v1/getThumbnail\\x",
            "https://dearrow-thumb.ajay.app/api/v1/get Thumbnail",
        ).forEach { assertFalse(DeArrowThumbnailPolicy.isAllowed(it), it) }
    }

    /** AC-28: rejected while thumbnails are off (no request), allowed when on; 307 only to an allowed host. */
    @Test
    fun ac28LoaderFollowsTheToggleAndChecksEveryRedirectHop() {
        assertIs<ErrorResult>(execute(thumbUrl))
        assertTrue(requestedHosts().isEmpty())

        thumbnailsOn = true
        deArrowStatus = HttpStatusCode.TemporaryRedirect
        val result = execute(thumbUrl)
        assertIs<SuccessResult>(result, (result as? ErrorResult)?.throwable?.toString())
        assertEquals(listOf("dearrow-thumb.ajay.app", "i.ytimg.com"), requestedHosts().distinct())

        requests.clear()
        assertIs<ErrorResult>(execute("$thumbUrl&to=https%3A%2F%2Fevil.com%2Fx.png"))
        assertEquals(listOf("dearrow-thumb.ajay.app"), requestedHosts())

        requests.clear()
        assertIs<ErrorResult>(execute("https://dearrow-thumb.ajay.app/api/v2/getThumbnail?videoID=aaaaaaaaaaa"))
        assertTrue(requestedHosts().isEmpty())
    }

    /** AC-27: the card shows the branded title (also in its content description); with None, the YouTube title. */
    @Test
    fun ac27VideoCardShowsTheBrandedTitle() = runComposeUiTest {
        var provider by mutableStateOf<VideoBrandingProvider>(
            VideoBrandingProvider { VideoBranding("Community title", null) },
        )
        setContent {
            TelvyRoot(deviceType = DeviceType.Desktop) {
                CompositionLocalProvider(LocalVideoBranding provides provider) {
                    VideoCard(video(), onClick = {}, modifier = Modifier.width(240.dp).testTag("card"))
                }
            }
        }
        waitUntil { onAllNodes(hasText("Community title")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("card").assert(hasText("Community title"))
            .assert(hasContentDescription("Community title", substring = true))
        provider = VideoBrandingProvider.None
        waitForIdle()
        onNodeWithTag("card").assert(hasText("YouTube title"))
            .assert(hasContentDescription("YouTube title", substring = true))
    }

    /** AC-27: TelvyImage shows [fallback] when its thumbnails fail to load (DeArrow answers 204). */
    @Test
    fun ac27FailedBrandedThumbnailFallsBackToTheYouTubeThumbnail() = runComposeUiTest {
        thumbnailsOn = true
        deArrowStatus = HttpStatusCode.NoContent
        SingletonImageLoader.setUnsafe(loader)
        setContent {
            TelvyRoot(deviceType = DeviceType.Desktop) {
                TelvyImage(
                    thumbnails = listOf(Thumbnail(thumbUrl, 1280, 720)),
                    contentDescription = null,
                    modifier = Modifier.width(240.dp).height(135.dp),
                    fallback = video().thumbnails,
                )
            }
        }
        waitUntil(timeoutMillis = 10_000) { "i.ytimg.com" in requestedHosts() }
        assertEquals(listOf("dearrow-thumb.ajay.app", "i.ytimg.com"), requestedHosts().distinct())
    }

    /** AC-27: the card asks for the branded Frame thumbnail once the branding arrives. */
    @Test
    fun ac27VideoCardLoadsTheBrandedThumbnail() = runComposeUiTest {
        thumbnailsOn = true
        deArrowStatus = HttpStatusCode.NoContent
        SingletonImageLoader.setUnsafe(loader)
        setContent {
            TelvyRoot(deviceType = DeviceType.Desktop) {
                CompositionLocalProvider(
                    LocalVideoBranding provides VideoBrandingProvider {
                        VideoBranding(null, Thumbnail(thumbUrl, 1280, 720))
                    },
                ) {
                    VideoCard(video(), onClick = {}, modifier = Modifier.width(240.dp))
                }
            }
        }
        waitUntil(timeoutMillis = 10_000) { "dearrow-thumb.ajay.app" in requestedHosts() }
        onAllNodes(hasText("YouTube title")).fetchSemanticsNodes().let { assertEquals(1, it.size) }
    }
}
