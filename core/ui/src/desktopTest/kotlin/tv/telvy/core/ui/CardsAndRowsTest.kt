package tv.telvy.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.runBlocking
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.component.TelvyCard
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalTestApi::class)
class CardsAndRowsTest {
    private val previous = Locale.getDefault()
    private lateinit var nav: NavHostController

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private fun video(live: Boolean = false) = Video(
        id = VideoId("aaaaaaaaaaa"),
        title = "Big Buck Bunny",
        channel = ChannelRef(ChannelId("UC" + "c".repeat(22)), "Blender"),
        duration = if (live) null else 4.minutes + 5.seconds,
        viewCount = 1_234,
        publishedAt = Clock.System.now() - 3.days,
        thumbnails = emptyList(),
        isLive = live,
    )

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    /** AC-11: badge, title, channel, views/date line, Role.Button, content description, TV focus highlight. */
    @Test
    fun ac11VideoCard() = runComposeUiTest {
        setContent {
            TelvyRoot(deviceType = DeviceType.Tv) {
                Box(Modifier.testTag("frame")) {
                    VideoCard(video(), onClick = {}, modifier = Modifier.width(240.dp).testTag("card"))
                }
            }
        }
        val card = onNodeWithTag("card")
        card.assert(hasText("4:05"))
            .assert(hasText("Big Buck Bunny"))
            .assert(hasText("Blender"))
            .assert(hasText("1.2K views · 3 days ago"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(hasContentDescription("Big Buck Bunny by Blender, 4:05, 1.2K views · 3 days ago"))
        val unfocused = onNodeWithTag("frame").captureToImage()
        card.requestFocus()
        card.assertIsFocused()
        waitForIdle()
        assertFalse(unfocused.samePixels(onNodeWithTag("frame").captureToImage()), "TV focus highlight")
    }

    /** AC-11: a live video shows the LIVE badge instead of a duration. */
    @Test
    fun ac11LiveVideoCardShowsLiveBadge() = runComposeUiTest {
        setContent {
            TelvyRoot(deviceType = DeviceType.Desktop) {
                VideoCard(video(live = true), onClick = {}, modifier = Modifier.testTag("card"))
            }
        }
        onNodeWithTag("card").assert(hasText("LIVE"))
    }

    /** library AC-24: progress 0.4 draws the bar and adds the watched percentage; null or 0 draws none. */
    @Test
    fun libraryAc24VideoCardProgressBar() = runComposeUiTest {
        var progress by mutableStateOf<Float?>(0.4f)
        val video = video()
        setContent {
            TelvyRoot(deviceType = DeviceType.Desktop) {
                VideoCard(video, onClick = {}, progress = progress, modifier = Modifier.width(240.dp).testTag("card"))
            }
        }
        onNodeWithTag(VideoCardTags.PROGRESS, useUnmergedTree = true).assertExists()
        val plainDescription = "Big Buck Bunny by Blender, 4:05, 1.2K views · 3 days ago"
        onNodeWithTag("card").assert(hasContentDescription("$plainDescription, Watched 40%"))
        listOf(null, 0f).forEach {
            progress = it
            waitForIdle()
            onNodeWithTag(VideoCardTags.PROGRESS, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("card").assert(hasContentDescription(plainDescription))
        }
    }

    private val rowItems = PagedList((0 until 12).map { "item$it" }, isLoading = false, error = null, endReached = true)

    /** AC-10 (TV): focus and scroll of a row survive navigating to a detail route and back. */
    @Test
    fun ac10RowRestoresFocusAndScrollAfterBack() = runComposeUiTest {
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(1000.dp, 700.dp)) {
                TelvyRoot(deviceType = DeviceType.Tv) {
                    NavHost(nav, startDestination = "list") {
                        composable("list") {
                            Column {
                                listOf("r1", "r2").forEach { row ->
                                    ContentRow(row, rowItems, key = { it }, onLoadMore = {}, onRetry = {}) { item ->
                                        val open = { nav.navigate("detail") }
                                        TelvyCard(onClick = open, modifier = Modifier.testTag("$row-$item")) {
                                            BasicText(item)
                                        }
                                    }
                                }
                            }
                        }
                        composable("detail") { BasicText("detail") }
                    }
                }
            }
        }
        waitForIdle()
        // Row 2 was focused earlier; only the most recently focused row takes focus back.
        onNodeWithTag("r2-item1").requestFocus()
        press(Key.DirectionUp)
        onNodeWithTag("r1-item0").requestFocus()
        repeat(3) { press(Key.DirectionRight) }
        press(Key.DirectionRight)
        press(Key.DirectionLeft)
        val card4 = onNodeWithTag("r1-item3")
        card4.assertIsFocused()
        val left = card4.getBoundsInRoot().left
        assert(left < onNodeWithTag("r2-item3").getBoundsInRoot().left) { "row 1 is scrolled" }

        press(Key.Enter)
        waitUntil { runOnIdle { nav.currentDestination?.route } == "detail" }
        runOnIdle { nav.popBackStack() }
        waitForIdle()
        waitUntil { runCatching { onNodeWithTag("r1-item3").assertIsFocused() }.isSuccess }
        onNodeWithTag("r1-item3").assertIsFocused()
        assertEquals(left, onNodeWithTag("r1-item3").getBoundsInRoot().left)
    }

    /** AC-10 (TV): a row that scrolls back into view in a LazyColumn does not take focus from the current row. */
    @Test
    fun ac10RowScrolledBackIntoViewDoesNotStealFocus() = runComposeUiTest {
        val column = LazyListState()
        setContent {
            Box(Modifier.requiredSize(1000.dp, 500.dp)) {
                TelvyRoot(deviceType = DeviceType.Tv) {
                    LazyColumn(state = column) {
                        items(6, key = { "row$it" }) { row ->
                            ContentRow(
                                title = "r$row",
                                state = rowItems,
                                key = { VideoKey(it) },
                                onLoadMore = {},
                                onRetry = {},
                            ) { item ->
                                TelvyCard(onClick = {}, modifier = Modifier.height(200.dp).testTag("r$row-$item")) {
                                    BasicText(item)
                                }
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("r0-item0").requestFocus()
        repeat(4) { press(Key.DirectionDown) }
        onNodeWithTag("r0-item0").assertDoesNotExist()
        repeat(3) { press(Key.DirectionUp) }
        onNodeWithTag("r1-item0").assertIsFocused()
        // Row 0 composes again while row 1 keeps focus.
        runOnIdle { runBlocking { column.scrollToItem(0) } }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        onNodeWithTag("r0-item0").assertExists()
        onNodeWithTag("r1-item0").assertIsFocused()
    }

    /** A value-class key like VideoId: lazy keys are converted to Strings (Android Bundle-safe). */
    @JvmInline
    private value class VideoKey(val value: String)
}

internal fun ImageBitmap.samePixels(other: ImageBitmap): Boolean {
    if (width != other.width || height != other.height) return false
    val a = toPixelMap()
    val b = other.toPixelMap()
    return (0 until height).all { y -> (0 until width).all { x -> a[x, y] == b[x, y] } }
}
