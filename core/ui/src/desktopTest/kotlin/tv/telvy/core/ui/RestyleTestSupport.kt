package tv.telvy.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.designsystem.theme.darkTelvyColors
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Shared fixtures and pixel/semantics probes of the cards-and-rows-restyle tests. */
internal val Colors = darkTelvyColors()

/** Fixed for the test run, so "3 days ago" never crosses a bucket while a test runs. */
private val FixturePublished = Clock.System.now() - 3.days - 1.hours

@Suppress("LongParameterList") // Every data shape of AC-6 / AC-14.
internal fun restyleVideo(
    n: Int = 0,
    title: String = "Big Buck Bunny",
    live: Boolean = false,
    channel: String = "Blender",
    viewCount: Long? = 1_234,
    duration: Duration? = 4.minutes + 5.seconds,
) = Video(
    id = VideoId("v" + n.toString().padStart(10, '0')),
    title = title,
    channel = ChannelRef(ChannelId("UC" + "c".repeat(22)), channel),
    duration = if (live) null else duration,
    viewCount = viewCount,
    publishedAt = if (viewCount == null) null else FixturePublished,
    thumbnails = emptyList(),
    isLive = live,
)

internal fun pagedOf(n: Int, loading: Boolean = false) = PagedList(
    items = (0 until n).map { restyleVideo(it) },
    isLoading = loading,
    error = null,
    endReached = !loading,
)

/** [content] inside a [width]×[height]dp window of [device] (TelvyRoot: theme, adaptive info, D-pad navigation). */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.screen(
    device: DeviceType,
    width: Dp = 1000.dp,
    height: Dp = 800.dp,
    content: @Composable () -> Unit,
) {
    setContent { Box(Modifier.requiredSize(width, height)) { TelvyRoot(deviceType = device) { content() } } }
    waitForIdle()
}

@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.press(key: Key) {
    onRoot().performKeyInput { pressKey(key) }
    waitForIdle()
}

/** Text layout of a text node (BasicText exposes GetTextLayoutResult): the resolved style, line count, overflow. */
internal fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
    val results = mutableListOf<TextLayoutResult>()
    fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
    return results.single()
}

@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.textNode(text: String) = onNode(hasText(text), useUnmergedTree = true)

internal val isFocusable = SemanticsMatcher("is focusable") {
    it.config.getOrNull(SemanticsProperties.Focused) != null
}

internal val hasProgress = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)

/** Whole-window pixels with helpers converting root-dp coordinates. */
@OptIn(ExperimentalTestApi::class)
internal class Pixels(test: ComposeUiTest) {
    private val image: ImageBitmap = test.onRoot().captureToImage()
    val map: PixelMap = image.toPixelMap()
    private val scale: Float = with(test.density) { 1.dp.toPx() }

    operator fun get(x: Dp, y: Dp): Color =
        map[(x.value * scale).toInt().coerceIn(0, map.width - 1), (y.value * scale).toInt().coerceIn(0, map.height - 1)]

    /** Pixels of [rect] (root dp). */
    fun all(rect: DpRect): List<Color> {
        val l = (rect.left.value * scale).toInt().coerceAtLeast(0)
        val t = (rect.top.value * scale).toInt().coerceAtLeast(0)
        val r = (rect.right.value * scale).toInt().coerceAtMost(map.width)
        val b = (rect.bottom.value * scale).toInt().coerceAtMost(map.height)
        return (t until b).flatMap { y -> (l until r).map { x -> map[x, y] } }
    }

    val pxPerDp: Float get() = scale
}

internal fun Color.near(other: Color, tolerance: Float = 3f / 255f): Boolean =
    abs(red - other.red) <= tolerance && abs(green - other.green) <= tolerance &&
        abs(blue - other.blue) <= tolerance && abs(alpha - other.alpha) <= tolerance

/** [top] composited over an opaque [bottom]. */
internal fun over(top: Color, bottom: Color): Color = top.compositeOver(bottom)

internal fun SemanticsNodeInteraction.bounds(): DpRect = getBoundsInRoot()

internal fun ImageBitmap.samePixelsAs(other: ImageBitmap): Boolean = samePixels(other)
