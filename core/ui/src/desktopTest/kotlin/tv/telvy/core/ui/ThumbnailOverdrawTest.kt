@file:OptIn(ExperimentalTestApi::class, coil3.annotation.DelicateCoilApi::class)

package tv.telvy.core.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import coil3.PlatformContext
import coil3.SingletonImageLoader
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.component.TelvyCard
import tv.telvy.core.designsystem.theme.TelvyColors
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * tv-performance AC-33 (rows pivot regression, 0.1.1): on TV a loaded thumbnail is painted over the row background
 * only, not over the card `surface` and the `surfaceVariant` placeholder as well. The TV pivot keeps two rows of
 * thumbnails on screen while the list scrolls, and the TA1 GPU is fill-bound, so every fill under a thumbnail costs.
 * The test image is half transparent: the pixel shows what was painted beneath it.
 */
class ThumbnailOverdrawTest {
    private val previous = Locale.getDefault()
    private val release = CompletableDeferred<Unit>()
    private val png: ByteArray = ByteArrayOutputStream().also {
        val image = BufferedImage(16, 9, BufferedImage.TYPE_INT_ARGB)
        for (x in 0 until 16) for (y in 0 until 9) image.setRGB(x, y, HalfRed)
        ImageIO.write(image, "png", it)
    }.toByteArray()
    private val client = createHttpClient(
        MockEngine {
            release.await()
            respond(png, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
        },
        NetworkConfig(userAgent = "Telvy/test", maxRetries = 0),
    )
    private val loader = createTelvyImageLoader(PlatformContext.INSTANCE, client, diskCacheDir = null)
    private val thumbnails = listOf(Thumbnail("https://i.ytimg.com/vi/aaaaaaaaaaa/hqdefault.jpg", 480, 360))

    @BeforeTest
    fun setUp() {
        Locale.setDefault(Locale.ENGLISH)
        SingletonImageLoader.setUnsafe(loader)
    }

    @AfterTest
    fun tearDown() {
        Locale.setDefault(previous)
        loader.shutdown()
        client.close()
    }

    /** AC-33: placeholder while loading; then the image over the background, for video and playlist cards. */
    @Test
    fun ac33LoadedThumbnailIsPaintedOverTheBackgroundOnly() = runComposeUiTest {
        lateinit var colors: TelvyColors
        screen(DeviceType.Tv) {
            colors = TelvyTheme.colors
            Row {
                // A focusable first, so neither card is focused (no focus overlay on the measured pixels).
                TelvyCard(onClick = {}, modifier = Modifier.width(50.dp)) {}
                VideoCard(
                    video = restyleVideo(1).copy(thumbnails = thumbnails),
                    onClick = {},
                    modifier = Modifier.width(224.dp).testTag(VIDEO),
                )
                PlaylistCard(
                    Playlist(
                        id = PlaylistId("PL" + "p".repeat(32)),
                        title = "Playlist",
                        owner = ChannelRef(ChannelId("UC" + "c".repeat(22)), "Owner"),
                        videoCount = null,
                        thumbnails = thumbnails,
                    ),
                    onClick = {},
                    modifier = Modifier.width(224.dp).testTag(PLAYLIST),
                )
            }
        }
        for (tag in listOf(VIDEO, PLAYLIST)) assertNear(colors.surfaceVariant, thumbnailPixel(tag), "$tag placeholder")
        release.complete(Unit)
        val overBackground = blend(colors.background)
        waitUntil(timeoutMillis = 10_000) {
            listOf(VIDEO, PLAYLIST).all { thumbnailPixel(it) != colors.surfaceVariant }
        }
        waitForIdle()
        for (tag in listOf(VIDEO, PLAYLIST)) {
            val under = "only the background under the image (not ${blend(colors.surface)})"
            assertNear(overBackground, thumbnailPixel(tag), "$tag: $under")
        }
    }

    /** Top-left quarter of the 16:9 thumbnail: clear of the badges and the focus ring. */
    private fun ComposeUiTest.thumbnailPixel(tag: String): Color {
        val bounds = onNodeWithTag(tag).getBoundsInRoot()
        val width = bounds.right - bounds.left
        return Pixels(this)[bounds.left + width / 4, bounds.top + width * 9 / 16 / 4]
    }

    private fun blend(under: Color) = Color(
        red = Red.red * Alpha + under.red * (1 - Alpha),
        green = Red.green * Alpha + under.green * (1 - Alpha),
        blue = Red.blue * Alpha + under.blue * (1 - Alpha),
    )

    private fun assertNear(expected: Color, actual: Color, message: String) {
        val distance = maxOf(abs(expected.red - actual.red), abs(expected.green - actual.green)) +
            abs(expected.blue - actual.blue)
        assertTrue(distance < Tolerance, "$message: expected $expected, was $actual")
    }

    private companion object {
        const val VIDEO = "video"
        const val PLAYLIST = "playlist"
        const val HalfRed = 0x80FF0000.toInt()
        const val Alpha = 0x80 / 255f
        val Red = Color(0xFFFF0000)
        const val Tolerance = 4f / 255f
    }
}
