@file:OptIn(ExperimentalTestApi::class)

package tv.telvy.feature.playlist

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.theme.TelvyShapes
import tv.telvy.core.designsystem.theme.darkTelvyColors
import tv.telvy.core.model.PlaylistId
import tv.telvy.data.youtube.api.PlaylistPage
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import java.util.Locale
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** screens-restyle AC-35, AC-36, AC-38, AC-39 (Playlist, S2). AC-37 runs unchanged in [PlaylistScreenTest]. */
class PlaylistRestyleTest {
    private val previous = Locale.getDefault()
    private val fake = FakeYouTubeSource().apply {
        playlistResult = AppResult.Success(PlaylistFixtures.page(0..5, next = null))
    }

    /** Holds `playlist(id)` while set (loading state of AC-36). */
    private var gate: CompletableDeferred<Unit>? = null
    private val source = object : YouTubeSource by fake {
        override suspend fun playlist(id: PlaylistId): AppResult<PlaylistPage> {
            gate?.await()
            return fake.playlist(id)
        }
    }

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private fun content(window: TestWindow): @Composable () -> Unit {
        val viewModel = PlaylistViewModel(PlaylistFixtures.playlist.id, source)
        return { Window(window) { PlaylistScreen(viewModel, onPlay = { _, _ -> }, onOpenChannel = {}) } }
    }

    /** AC-35: Play all is the Primary pill (primary fill) with the play icon; initial focus on Desktop and TV. */
    @Test
    fun ac35PlayAllPrimaryWithIcon() {
        listOf(TestWindow.Desktop, TestWindow.Tv).forEach { window ->
            windowTest(window) {
                setContent(content(window))
                awaitTag(PlaylistTags.PlayAll)
                val playAll = onNodeWithTag(PlaylistTags.PlayAll)
                playAll.assertIsFocused()
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                onNode(
                    hasTestTag(PlaylistTags.PlayAllIcon) and hasAnyAncestor(hasTestTag(PlaylistTags.PlayAll)),
                    useUnmergedTree = true,
                ).assertExists()
                val shape = playAll.fetchSemanticsNode().config[SemanticsProperties.Shape]
                assertEquals(TelvyShapes().pill, shape, "pill")
                val map = playAll.captureToImage().toPixelMap()
                val primary = darkTelvyColors().primary
                // Sampled on the vertical centre between the pill's rounded start and the icon.
                val sample = map[map.height / 2, map.height / 2]
                assertTrue(sample.near(primary), "Primary fill, was $sample")
            }
        }
    }

    /** AC-36: each item shows its 1-based position before the card. */
    @Test
    fun ac36Positions() = windowTest(TestWindow.Desktop) {
        setContent(content(TestWindow.Desktop))
        awaitTag(PlaylistTags.Items)
        for (n in 0..5) {
            val id = PlaylistFixtures.videoId(n)
            onNodeWithTag(PlaylistTags.position(id), useUnmergedTree = true).assertTextEquals("${n + 1}")
            val number = onNodeWithTag(PlaylistTags.position(id), useUnmergedTree = true).getBoundsInRoot()
            assertTrue(number.right <= onNodeWithTag(PlaylistTags.item(id)).getBoundsInRoot().left, "before the card")
        }
    }

    /**
     * AC-36: while loading, the header placeholder and skeleton cards fill the item slots (one progress node); a
     * skeleton has exactly the bounds of the loaded item in the same slot, so the focused index is kept.
     */
    @Test
    fun ac36SkeletonMatchesItemBounds() = windowTest(TestWindow.Desktop) {
        val hold = CompletableDeferred<Unit>().also { gate = it }
        setContent(content(TestWindow.Desktop))
        awaitTag(PlaylistTags.Loading)
        onNodeWithTag(PlaylistTags.HeaderPlaceholder).assertExists()
        val progress = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        assertEquals(1, onAllNodes(progress).fetchSemanticsNodes().size, "one progress node")
        val skeletons = (0..1).map { onNodeWithTag(PlaylistTags.placeholder(it)).getBoundsInRoot() }
        hold.complete(Unit)
        awaitTag(PlaylistTags.PlayAll)
        val items = (0..1).map { onNodeWithTag(PlaylistTags.item(PlaylistFixtures.videoId(it))).getBoundsInRoot() }
        assertEquals(skeletons, items)
        assertEquals(0, onAllNodes(progress).fetchSemanticsNodes().size)
    }

    /** AC-38 (TV): header and items lie inside the overscan contentPadding (48 × 27 dp). */
    @Test
    fun ac38TvOverscan() = windowTest(TestWindow.Tv) {
        setContent(content(TestWindow.Tv))
        awaitTag(PlaylistTags.Items)
        val window = onNode(isRoot()).getBoundsInRoot()
        // The overscan once (TV spacing audit: it was doubled, 96/54dp): the header sits on the 48/27dp safe area.
        val header = onNodeWithTag(PlaylistTags.Header).getBoundsInRoot()
        assertEquals(48f, header.left.value, 0.5f, "header start")
        assertEquals(27f, header.top.value, 0.5f, "header top")
        // designsystem-v2 §3.5a: the items scroll up to the top, bottom and end screen edges, 40dp (≥ glow bleed)
        // after the header pane; the first item sits on the top safe area, the cards inside the end safe area.
        val items = onNodeWithTag(PlaylistTags.Items).getBoundsInRoot()
        assertEquals(window.right, items.right, "items edge to edge (end)")
        assertEquals(window.top, items.top, "items edge to edge (top)")
        assertEquals(window.bottom, items.bottom, "items edge to edge (bottom)")
        assertEquals(40f, (items.left - header.right).value, 0.5f, "pane gap")
        val first = onNodeWithTag(PlaylistTags.item(PlaylistFixtures.videoId(0))).getBoundsInRoot()
        assertEquals(27f, first.top.value, 0.5f, "first item on the top safe area")
        assertTrue(first.right <= window.right - 48.dp, "items inside the end overscan")
    }

    /** AC-39: playlist item cards keep the card semantics (Role.Button and a content description). */
    @Test
    fun ac39CardSemantics() = windowTest(TestWindow.Desktop) {
        setContent(content(TestWindow.Desktop))
        awaitTag(PlaylistTags.Items)
        onNodeWithTag(PlaylistTags.item(PlaylistFixtures.videoId(0)))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        onNode(hasContentDescription("Video 0", substring = true)).assertExists()
    }
}

private fun Color.near(other: Color): Boolean =
    abs(red - other.red) < 0.02f && abs(green - other.green) < 0.02f && abs(blue - other.blue) < 0.02f
