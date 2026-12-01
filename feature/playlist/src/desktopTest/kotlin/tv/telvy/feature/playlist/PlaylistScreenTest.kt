@file:OptIn(ExperimentalTestApi::class)

package tv.telvy.feature.playlist

import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@Suppress("TooManyFunctions") // One test per acceptance criterion and device.
class PlaylistScreenTest {
    private val previous = Locale.getDefault()
    private val source = FakeYouTubeSource().apply {
        playlistResult = AppResult.Success(PlaylistFixtures.page(0..5, next = null))
    }
    private val played = mutableListOf<Pair<VideoId, PlaylistId>>()
    private val channels = mutableListOf<ChannelId>()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private fun content(window: TestWindow): @Composable () -> Unit {
        val viewModel = PlaylistViewModel(PlaylistFixtures.playlist.id, source)
        return {
            Window(window) {
                PlaylistScreen(viewModel, onPlay = { v, p -> played += v to p }, onOpenChannel = { channels += it })
            }
        }
    }

    /**
     * AC-46: Play all plays the first video, an item plays itself, both in playlist context; owner opens channel
     * (screens-restyle AC-35/AC-37).
     */
    @Test
    fun ac46PlayAllItemAndOwner() = windowTest(TestWindow.Desktop) {
        setContent(content(TestWindow.Desktop))
        awaitTag(PlaylistTags.PlayAll)
        onNodeWithTag(PlaylistTags.PlayAll).performClick()
        onNodeWithTag(PlaylistTags.item(PlaylistFixtures.videoId(2))).performClick()
        onNodeWithTag(PlaylistTags.Owner).performClick()
        waitForIdle()
        val id = PlaylistFixtures.playlist.id
        assertEquals(listOf(PlaylistFixtures.videoId(0) to id, PlaylistFixtures.videoId(2) to id), played)
        assertEquals(listOf(Fixtures.channel.id), channels)
    }

    /**
     * AC-46 (TV): Play all has initial focus; Enter on it and on a focused item plays in playlist context
     * (screens-restyle AC-35/AC-37).
     */
    @Test
    fun ac46TvRemote() = windowTest(TestWindow.Tv) {
        setContent(content(TestWindow.Tv))
        awaitTag(PlaylistTags.PlayAll)
        onNodeWithTag(PlaylistTags.PlayAll).assertIsFocused()
        press(Key.Enter)
        press(Key.DirectionRight)
        onNodeWithTag(PlaylistTags.item(PlaylistFixtures.videoId(0))).assertIsFocused()
        press(Key.DirectionRight)
        press(Key.Enter)
        val id = PlaylistFixtures.playlist.id
        assertEquals(listOf(PlaylistFixtures.videoId(0) to id, PlaylistFixtures.videoId(1) to id), played)
    }

    /** AC-46: header shows title, owner, video count and description (screens-restyle AC-37). */
    @Test
    fun ac46Header() = windowTest(TestWindow.Desktop) {
        setContent(content(TestWindow.Desktop))
        awaitTag(PlaylistTags.Header)
        listOf("Sample list", "Sample Channel", "6 videos", "About").forEach {
            onNode(hasText(it) and hasAnyAncestor(hasTestTag(PlaylistTags.Header))).assertIsDisplayed()
        }
    }

    /**
     * AC-45 (UI): a header failure shows the localized ErrorState; Retry loads the playlist
     * (screens-restyle AC-37).
     */
    @Test
    fun ac45HeaderFailureShowsErrorState() = windowTest(TestWindow.Desktop) {
        source.playlistResult = AppResult.Failure(AppError.Network("offline"))
        setContent(content(TestWindow.Desktop))
        awaitNode(hasText("Retry"))
        source.playlistResult = AppResult.Success(PlaylistFixtures.page(0..1, next = null))
        onNode(hasText("Retry")).performClick()
        awaitTag(PlaylistTags.PlayAll)
    }

    /**
     * AC-49 (TV): header column on the left, items on the right, inside the overscan padding (screens-restyle
     * AC-37/AC-38).
     */
    @Test
    fun ac49TvLayout() = windowTest(TestWindow.Tv) {
        setContent(content(TestWindow.Tv))
        awaitTag(PlaylistTags.Items)
        assertSideBySide(expectedLeft = 48.dp)
    }

    /** AC-49 (Desktop): as TV, without overscan padding (screens-restyle AC-37). */
    @Test
    fun ac49DesktopLayout() = windowTest(TestWindow.Desktop) {
        setContent(content(TestWindow.Desktop))
        awaitTag(PlaylistTags.Items)
        assertSideBySide(expectedLeft = 0.dp)
    }

    /** AC-49 (Phone compact): header, then items (the header is the first item of the list; screens-restyle AC-37). */
    @Test
    fun ac49PhoneLayout() = windowTest(TestWindow.Phone) {
        setContent(content(TestWindow.Phone))
        awaitTag(PlaylistTags.Header)
        assertTrue(headerInsideItems())
        val header = onNodeWithTag(PlaylistTags.Header).getBoundsInRoot()
        val first = onNodeWithTag(PlaylistTags.item(PlaylistFixtures.videoId(0))).getBoundsInRoot()
        assertTrue(first.top >= header.bottom)
    }

    private fun ComposeUiTest.assertSideBySide(expectedLeft: androidx.compose.ui.unit.Dp) {
        val header = onNodeWithTag(PlaylistTags.Header).getBoundsInRoot()
        val items = onNodeWithTag(PlaylistTags.Items).getBoundsInRoot()
        assertEquals(expectedLeft, header.left)
        assertTrue(items.left >= header.right)
        assertFalse(headerInsideItems())
    }

    private fun ComposeUiTest.headerInsideItems(): Boolean = onAllNodes(
        hasTestTag(PlaylistTags.Header) and hasAnyAncestor(hasTestTag(PlaylistTags.Items)),
    ).fetchSemanticsNodes().isNotEmpty()
}
