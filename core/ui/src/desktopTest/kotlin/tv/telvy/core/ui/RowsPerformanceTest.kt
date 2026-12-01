package tv.telvy.core.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import coil3.PlatformContext
import coil3.request.ImageRequest
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * tv-performance AC-30 and AC-32 (cards-and-rows-restyle §3.3 performance notes): a card's image is composed with
 * the card, not in a measure-time subcomposition; the thumbnail for the measured width is picked by the image loader;
 * row items have content types; a card given an equal but re-created video does not recompose.
 */
@OptIn(ExperimentalTestApi::class)
class RowsPerformanceTest {
    private val previous = Locale.getDefault()
    private val probe = RowCompositionProbe()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private val thumbnails = listOf(120, 320, 480, 1280).map {
        Thumbnail("https://i.ytimg.com/vi/x/$it.jpg", it, it * 9 / 16)
    }

    /**
     * tv-performance AC-30: `TelvyImage` composes its image in the caller's composition. Its parent here never measures
     * it, so a `BoxWithConstraints` (composed only when measured) would never compose the image.
     */
    @Test
    fun ac30ImageIsComposedWithoutAMeasurePass() = runComposeUiTest {
        screen(DeviceType.Tv) {
            CompositionLocalProvider(LocalRowProbe provides probe) {
                Layout(content = { TelvyImage(thumbnails, contentDescription = null) }) { _, _ -> layout(0, 0) {} }
            }
        }
        assertEquals(1, probe.images)
    }

    /** tv-performance AC-30: the loader requests bestFor(resolved width); an undefined width picks like bestFor(0). */
    @Test
    fun ac30LoaderPicksTheThumbnailForTheResolvedWidth() {
        val requested = mutableListOf<String>()
        val client = createHttpClient(
            MockEngine { request ->
                requested += request.url.toString()
                respond("", HttpStatusCode.NotFound)
            },
            NetworkConfig(userAgent = "Telvy/test"),
        )
        val loader = createTelvyImageLoader(PlatformContext.INSTANCE, client, diskCacheDir = null)
        fun load(width: Int?) = runBlocking {
            val builder = ImageRequest.Builder(PlatformContext.INSTANCE).data(thumbnails.last().url)
            builder.extras[ThumbnailsExtra] = thumbnails
            if (width != null) builder.size(width, width)
            loader.execute(builder.build())
        }
        try {
            load(300)
            load(481)
            load(null)
            assertEquals(
                listOf(
                    "https://i.ytimg.com/vi/x/320.jpg",
                    "https://i.ytimg.com/vi/x/1280.jpg",
                    "https://i.ytimg.com/vi/x/120.jpg",
                ),
                requested,
            )
        } finally {
            loader.shutdown()
            client.close()
        }
    }

    /** tv-performance AC-30: cards, the "All" tile and skeletons have content types (one reuse pool each). */
    @Test
    fun ac30RowItemsHaveContentTypes() = runComposeUiTest {
        val list = LazyListState()
        val state = pagedOf(2, loading = true)
        screen(DeviceType.Tv, 1920.dp, 600.dp) {
            ContentRow("Row", state, key = { it.id }, onLoadMore = {}, onRetry = {}, onShowAll = {}, listState = list) {
                VideoCard(it, onClick = {})
            }
        }
        val types = list.layoutInfo.visibleItemsInfo.map { it.contentType }
        assertEquals(4, types.size, "$types")
        assertEquals(types[0], types[1])
        assertEquals(3, types.toSet().size, "card, All and skeleton types differ: $types")
        assertTrue(types.none { it == null }, "$types")
    }

    /**
     * tv-performance AC-32: `compose-stability.conf` makes the core:model types stable, so a card given an equal but
     * re-created `Video` (e.g. the Continue watching row re-read from its source) does not recompose.
     */
    @Test
    fun ac32EqualVideoDoesNotRecomposeTheCard() = runComposeUiTest {
        var video by mutableStateOf(restyleVideo(1), neverEqualPolicy())
        val onClick = {}
        screen(DeviceType.Tv) {
            CompositionLocalProvider(LocalRowProbe provides probe) { VideoCard(video, onClick = onClick) }
        }
        repeat(3) {
            video = video.copy(channel = video.channel.copy(), thumbnails = video.thumbnails.toList())
            waitForIdle()
        }
        assertEquals(mapOf(video.id.value to 1), probe.cards.toMap())
    }
}
