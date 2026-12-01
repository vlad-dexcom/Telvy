package tv.telvy.feature.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.memory.MemoryCache
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.model.Storyboard
import tv.telvy.core.model.StoryboardLevel
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.core.ui.createTelvyImageLoader
import tv.telvy.data.youtube.api.Chapter
import tv.telvy.player.testing.PlayerFixtures
import java.awt.Color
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
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** progressive-seek PR-2 on the screen (TV keys): AC-18, AC-19 and the #87 follow-ups. */
@Suppress("TooManyFunctions")
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class, DelicateCoilApi::class)
class SeekThumbnailScreenTest {
    private val previousLocale = Locale.getDefault()
    private val previousSink = Log.sink
    private val previousLevel = Log.minLevel
    private val logs = RecordingLogSink()
    private val events = mutableListOf<String>()
    private val probe = PlayerCompositionProbe()
    private val scheduler = TestCoroutineScheduler()
    private var windowFocused by mutableStateOf(true)
    private var shown by mutableStateOf(true)

    /** Every HTTP request the image loader sent (the only client sprites may use, AC-19). */
    private val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val client = HttpClient(
        MockEngine { request ->
            val url = request.url.toString()
            requests += url
            val sheet = Regex("/M(\\d+)\\.jpg").find(url)?.groupValues?.get(1)?.toInt()
            if (sheet == null || "fail" in url) {
                respond("", HttpStatusCode.NotFound)
            } else {
                respond(sheetPng(sheet), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
            }
        },
    )
    private val loader = createTelvyImageLoader(PlatformContext.INSTANCE, client, diskCacheDir = null)

    @BeforeTest
    fun setUp() {
        Locale.setDefault(Locale.ENGLISH)
        Log.sink = logs
        Log.minLevel = LogLevel.Verbose
        SingletonImageLoader.setUnsafe(loader)
    }

    @AfterTest
    fun tearDown() {
        Locale.setDefault(previousLocale)
        Log.sink = previousSink
        Log.minLevel = previousLevel
        Dispatchers.resetMain()
        loader.shutdown()
        client.close()
    }

    /** 160×90 frames, 5×5 per sheet, one every 2 s: 3600 frames in 144 sheets for 2 h. */
    private fun storyboard(path: String = "sb") = Storyboard(
        listOf(
            StoryboardLevel(
                urls = List(Sheets) { "https://i.ytimg.com/$path/$VideoId/storyboard3_L2/M$it.jpg?sqp=x&sigh=rs" },
                frameWidth = FrameWidth,
                frameHeight = FrameHeight,
                columns = Grid,
                rows = Grid,
                frameCount = Sheets * Grid * Grid,
                frameDuration = 2.seconds,
            ),
        ),
    )

    @Suppress("LongParameterList")
    private fun ComposeUiTest.player(
        storyboard: Storyboard? = storyboard(),
        position: Duration = 10.minutes,
        overlay: Boolean = false,
        live: Boolean = false,
        chapters: List<Chapter> = emptyList(),
    ): PlayerHarness {
        val source = PlayerTestData.source().apply {
            val video = PlayerTestData.video.let {
                if (live) {
                    it.copy(
                        isLive = true,
                        duration = null
                    )
                } else {
                    it.copy(duration = 2.hours)
                }
            }
            videoDetailsResult = AppResult.Success(PlayerTestData.details.copy(video = video, chapters = chapters))
            val streams = if (live) {
                PlayerFixtures.liveItem(PlayerTestData.videoId).streams.copy(isLive = true)
            } else {
                PlayerFixtures.streamInfo(PlayerTestData.videoId)
            }
            streamsResult = AppResult.Success(streams.copy(storyboard = storyboard))
        }
        Dispatchers.setMain(UnconfinedTestDispatcher(scheduler))
        val h = runOnIdle { PlayerHarness(source = source) }
        val window = object : WindowInfo {
            override val isWindowFocused: Boolean get() = windowFocused
            override val containerSize: IntSize get() = IntSize(960, 540)
        }
        setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f),
                LocalPlayerProbe provides probe,
                LocalWindowInfo provides window,
            ) {
                Box(Modifier.requiredSize(960.dp, 540.dp)) {
                    TelvyRoot(deviceType = DeviceType.Tv) {
                        if (shown) {
                            PlayerScreen(
                                viewModel = h.viewModel,
                                surfaceRenderer = h.engine.surfaceRenderer,
                                onNavigate = {},
                                onOpenChannel = {},
                                onBack = { events += "back" },
                            )
                        }
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle {
            h.controller.becomeReady()
            if (!live) {
                h.controller.setDuration(2.hours)
                h.controller.advanceTo(position)
            }
            if (!overlay) h.viewModel.hideOverlay()
        }
        waitForIdle()
        return h
    }

    private fun ComposeUiTest.down(key: Key) {
        onRoot().performKeyInput { keyDown(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.up(key: Key) {
        onRoot().performKeyInput { keyUp(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.tap(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    /** As in ProgressiveSeekScreenTest: the view model's clock and the Compose clock advance together. */
    private fun ComposeUiTest.hold(millis: Long) {
        val start = mainClock.currentTime
        var passed = 0L
        while (passed < millis) {
            val step = minOf(Step, millis - passed)
            passed += step
            scheduler.advanceTimeBy(step)
            scheduler.runCurrent()
            val behind = start + passed - mainClock.currentTime
            if (behind > 0) mainClock.advanceTimeBy(behind)
            waitForIdle()
        }
    }

    private fun ComposeUiTest.exists(tag: String): Boolean =
        onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /** The thumbnail's centre pixel (RGB). */
    private fun ComposeUiTest.thumbnailCentre(): Int {
        val image = onNodeWithTag(PlayerTags.SEEK_THUMBNAIL).captureToImage().toAwtImage()
        return image.getRGB(image.width / 2, image.height / 2) and 0xFFFFFF
    }

    /** Waits until the thumbnail shows the frame at the gesture's target (its sheet may still be loading). */
    private fun ComposeUiTest.awaitFrameAtTarget(h: PlayerHarness) {
        val target = h.viewModel.scrub.value!!.target
        val expected = frameColour((target / 2.seconds).toInt())
        waitUntil(timeoutMillis = 10_000) { exists(PlayerTags.SEEK_THUMBNAIL) && thumbnailCentre() == expected }
    }

    /** AC-18: while holding, SEEK_THUMBNAIL sits above SEEK_DELTA and draws the frame at the target, cropped. */
    @Test
    fun progressiveSeekAc18ThumbnailShowsTheCroppedFrameAboveThePill() = runComposeUiTest {
        val h = player()
        down(Key.DirectionRight)
        assertFalse(exists(PlayerTags.SEEK_THUMBNAIL), "not before the hold starts")
        hold(1000)
        awaitFrameAtTarget(h)
        val thumbnail = onNodeWithTag(PlayerTags.SEEK_THUMBNAIL).getBoundsInRoot()
        val pill = onNodeWithTag(PlayerTags.SEEK_DELTA).getBoundsInRoot()
        assertTrue(thumbnail.bottom <= pill.top, "above the pill: $thumbnail, $pill")
        assertEquals(200f, (thumbnail.right - thumbnail.left).value, "200 dp on TV")
        hold(1500)
        awaitFrameAtTarget(h)
        up(Key.DirectionRight)
        assertFalse(exists(PlayerTags.SEEK_THUMBNAIL), "gone after the commit")
        assertTrue(logs.entries.none { "ytimg" in it.message || "/sb/" in it.message }, "${logs.entries}")
    }

    /** AC-18: a tap, a live item and an item without a storyboard show no thumbnail and request no sprite. */
    @Test
    fun progressiveSeekAc18NoThumbnailForTapsLiveOrWithoutStoryboard() {
        runComposeUiTest {
            player()
            down(Key.DirectionRight)
            hold(300)
            assertFalse(exists(PlayerTags.SEEK_THUMBNAIL))
            up(Key.DirectionRight)
        }
        runComposeUiTest {
            val h = player(live = true)
            assertEquals(null, h.viewModel.storyboard.value)
            down(Key.DirectionRight)
            hold(2000)
            assertFalse(exists(PlayerTags.SEEK_THUMBNAIL))
            up(Key.DirectionRight)
        }
        runComposeUiTest {
            player(storyboard = null)
            down(Key.DirectionRight)
            hold(2000)
            assertFalse(exists(PlayerTags.SEEK_THUMBNAIL))
            up(Key.DirectionRight)
        }
        assertEquals(emptyList(), requests.toList())
    }

    /** AC-18: a sprite that fails to load shows no thumbnail and logs no URL. */
    @Test
    fun progressiveSeekAc18SpriteFailureShowsNothing() = runComposeUiTest {
        player(storyboard = storyboard(path = "fail"))
        down(Key.DirectionRight)
        hold(1000)
        waitUntil(timeoutMillis = 10_000) { requests.isNotEmpty() }
        hold(2000)
        waitForIdle()
        assertFalse(exists(PlayerTags.SEEK_THUMBNAIL))
        up(Key.DirectionRight)
        assertTrue(logs.entries.none { "ytimg" in it.message || "fail" in it.message }, "${logs.entries}")
    }

    /**
     * AC-19: sprites come only through the app ImageLoader, at most one new request per tick, each sheet once; the
     * hold neither recomposes the overlay nor the thumbnail per tick; the sheets leave the memory cache with the
     * player.
     */
    @Test
    fun progressiveSeekAc19OneSpriteRequestPerTickAtMostThroughTheImageLoader() = runComposeUiTest {
        val h = player(overlay = true)
        tap(Key.DirectionDown)
        onNodeWithTag(PlayerTags.SEEK_BAR).assertIsFocused()
        val overlay = probe.overlayCompositions
        down(Key.DirectionRight)
        val compositions = probe.seekThumbnailCompositions
        repeat(Ticks) {
            hold(Tick)
            assertTrue(probe.seekThumbnailRequests <= it + 1, "requests ${probe.seekThumbnailRequests} by tick $it")
        }
        awaitFrameAtTarget(h)
        val sheets = (h.viewModel.scrub.value!!.target / 2.seconds).toInt() / (Grid * Grid) + 1
        up(Key.DirectionRight)
        assertEquals(overlay, probe.overlayCompositions, "overlay recomposed")
        // One composition per sheet change plus the hold's start and end, never one per tick.
        assertTrue(probe.seekThumbnailCompositions - compositions <= sheets + 2, "${probe.seekThumbnailCompositions}")
        val urls = requests.toList()
        assertTrue(urls.isNotEmpty() && urls.all { it.startsWith("https://i.ytimg.com/sb/") }, "${urls.size}")
        assertEquals(urls.distinct(), urls, "each sheet is fetched once")
        val keys = storyboard().levels.single().urls.map(MemoryCache::Key)
        assertTrue(keys.any { loader.memoryCache!!.keys.contains(it) }, "cached while the player is shown")
        shown = false
        waitForIdle()
        assertTrue(keys.none { loader.memoryCache!!.keys.contains(it) }, "freed with the player")
    }

    /**
     * #87 follow-up: during a gesture the chapter/time line is hidden (the preview cluster above the bar covers it)
     * and the cluster shows the preview's chapter and time; the line is back after the commit.
     */
    @Test
    fun progressiveSeekChapterLineGivesWayToThePreviewCluster() = runComposeUiTest {
        val chapters = listOf(Chapter(Duration.ZERO, "Intro"), Chapter(1.hours, "Second"))
        player(position = 110.minutes, overlay = true, chapters = chapters)
        tap(Key.DirectionDown)
        val title = onNodeWithTag(PlayerTags.CHAPTER_TITLE).getBoundsInRoot()
        assertTrue(brightPixels(title) > 0, "title drawn before the gesture")
        assertFalse(exists(PlayerTags.SEEK_PREVIEW_TIME))
        down(Key.DirectionLeft)
        hold(2000)
        assertTrue(exists(PlayerTags.SEEK_PREVIEW_TIME))
        assertEquals(0, brightPixels(title), "title hidden during the gesture")
        assertEquals(
            "Second",
            onNodeWithTag(PlayerTags.CHAPTER_TITLE).fetchSemanticsNode().config
                .let { it[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString() }
        )
        up(Key.DirectionLeft)
        assertFalse(exists(PlayerTags.SEEK_PREVIEW_TIME))
        assertTrue(brightPixels(title) > 0, "title back after the commit")
    }

    private fun ComposeUiTest.brightPixels(bounds: DpRect): Int {
        val image = onRoot().captureToImage().toAwtImage()
        var count = 0
        // Density 1: dp = px.
        for (x in bounds.left.value.toInt() until bounds.right.value.toInt().coerceAtMost(image.width)) {
            for (y in bounds.top.value.toInt() until bounds.bottom.value.toInt().coerceAtMost(image.height)) {
                val c = Color(image.getRGB(x, y))
                if (c.red > Bright && c.green > Bright && c.blue > Bright) count++
            }
        }
        return count
    }

    /**
     * #87 follow-up: a Back that cancelled a gesture and whose KeyUp never arrived (the window lost focus) does not
     * swallow the next Back.
     */
    @Test
    fun progressiveSeekWindowFocusLossForgetsTheCancellingBack() = runComposeUiTest {
        val h = player(storyboard = null)
        down(Key.DirectionRight)
        hold(2000)
        down(Key.Back)
        assertEquals(null, h.viewModel.scrub.value)
        windowFocused = false
        waitForIdle()
        windowFocused = true
        waitForIdle()
        up(Key.DirectionRight)
        // The Back KeyUp went to another window; the next Back-type key (Esc: Back is still "down" for the test's
        // key injection) must act.
        tap(Key.Escape)
        assertEquals(listOf("back"), events)
        assertEquals(emptyList(), h.controller.commands.filter { it.startsWith("seek") })
    }

    private companion object {
        const val VideoId = "dQw4w9WgXcQ"
        const val Step = 50L
        const val Tick = 250L
        const val Ticks = 14
        const val Sheets = 144
        const val Grid = 5
        const val FrameWidth = 160
        const val FrameHeight = 90
        const val Bright = 200

        /** A distinct colour per frame index. */
        fun frameColour(index: Int): Int =
            ((index * 37 + 40) % 256 shl 16) or ((index * 91 + 20) % 256 shl 8) or ((index * 13 + 60) % 256)

        fun sheetPng(sheet: Int): ByteArray {
            val image = BufferedImage(FrameWidth * Grid, FrameHeight * Grid, BufferedImage.TYPE_INT_RGB)
            val g = image.createGraphics()
            repeat(Grid * Grid) { i ->
                g.color = Color(frameColour(sheet * Grid * Grid + i))
                g.fillRect(i % Grid * FrameWidth, i / Grid * FrameHeight, FrameWidth, FrameHeight)
            }
            g.dispose()
            return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
        }
    }
}
