@file:OptIn(ExperimentalTestApi::class)

package tv.telvy.feature.channel

import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import kotlinx.coroutines.CompletableDeferred
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.Thumbnail
import tv.telvy.data.youtube.api.ChannelDetails
import tv.telvy.data.youtube.api.ChannelTab
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** screens-restyle AC-32…AC-34, AC-38, AC-39 (Channel, S2). AC-37 runs unchanged in [ChannelScreenTest]. */
@Suppress("TooManyFunctions") // One test per acceptance criterion.
class ChannelRestyleTest {
    private val previous = Locale.getDefault()
    private val fake = FakeYouTubeSource().apply {
        channelResult = AppResult.Success(withBanner(ChannelFixtures.details()))
        channelTabResult = AppResult.Success(Page(ChannelFixtures.videos(0..9), next = null))
    }

    /** Holds `channel(id)` while set (loading state of AC-34). */
    private var channelGate: CompletableDeferred<Unit>? = null
    private val source = object : YouTubeSource by fake {
        override suspend fun channel(id: ChannelId): AppResult<ChannelDetails> {
            channelGate?.await()
            return fake.channel(id)
        }
    }
    private lateinit var viewModel: ChannelViewModel

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private fun withBanner(details: ChannelDetails) =
        details.copy(banners = listOf(Thumbnail("https://yt3.googleusercontent.com/banner", 2560, 424)))

    private fun content(window: TestWindow): @Composable () -> Unit {
        viewModel = ChannelViewModel(ChannelFixtures.details().channel.id, source)
        return { Window(window) { ChannelScreen(viewModel, onOpenVideo = {}, onOpenPlaylist = {}) } }
    }

    private val progress = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)

    /** AC-32: tabs are TelvyTabs (Role.Tab); Right/Left move focus without changing selectedTab; Enter selects. */
    @Test
    fun ac32TabsSelectOnEnterOnly() = windowTest(TestWindow.Tv) {
        setContent(content(TestWindow.Tv))
        awaitNode(hasText("Video 0"))
        ChannelTab.entries.filter { it in ChannelFixtures.details().tabs }.forEach {
            onNodeWithTag(ChannelTags.tab(it)).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        }
        onNodeWithTag(ChannelTags.tab(ChannelTab.Videos)).assertIsFocused().assertIsSelected()
        press(Key.DirectionRight)
        onNodeWithTag(ChannelTags.tab(ChannelTab.Shorts)).assertIsFocused().assertIsNotSelected()
        press(Key.DirectionRight)
        press(Key.DirectionLeft)
        onNodeWithTag(ChannelTags.tab(ChannelTab.Shorts)).assertIsFocused()
        assertEquals(ChannelTab.Videos, viewModel.state.value.selectedTab, "focus never selects")
        onNodeWithTag(ChannelTags.grid(ChannelTab.Videos)).assertExists()
        press(Key.Enter)
        assertEquals(ChannelTab.Shorts, viewModel.state.value.selectedTab)
        onNodeWithTag(ChannelTags.tab(ChannelTab.Shorts)).assertIsSelected()
        awaitTag(ChannelTags.grid(ChannelTab.Shorts))
    }

    /**
     * AC-33: banner, circular avatar, name and subscriber count; the banner has exactly one gradient layer and no
     * blur anywhere in the header (structure checked through test tags and the layout nodes' modifiers).
     */
    @Test
    fun ac33HeaderStructure() = windowTest(TestWindow.Desktop) {
        setContent(content(TestWindow.Desktop))
        awaitTag(ChannelTags.Header)
        val inHeader = hasAnyAncestor(hasTestTag(ChannelTags.Header))
        listOf(ChannelTags.Banner, ChannelTags.Avatar, ChannelTags.Name, ChannelTags.Meta).forEach {
            onNode(hasTestTag(it) and inHeader, useUnmergedTree = true).assertExists()
        }
        onNode(hasText("Sample Channel") and inHeader).assertExists()
        onNode(hasText("@sample · 1M subscribers") and inHeader).assertExists()
        val avatar = onNodeWithTag(ChannelTags.Avatar, useUnmergedTree = true).getBoundsInRoot()
        assertEquals(avatar.width, avatar.height, "circular avatar")
        val gradients = onAllNodes(
            hasTestTag(ChannelTags.BannerGradient) and hasAnyAncestor(hasTestTag(ChannelTags.Banner)),
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
        assertEquals(1, gradients.size, "a single gradient layer")
        val headerNodes = onAllNodes(inHeader or hasTestTag(ChannelTags.Header), useUnmergedTree = true)
            .fetchSemanticsNodes()
        val modifiers = headerNodes.flatMap { node -> node.layoutInfo.getModifierInfo().map { it.modifier.toString() } }
        assertTrue(modifiers.none { it.contains("Blur", ignoreCase = true) }, "no blur modifier")
    }

    /** AC-34: loading shows the static header placeholder and skeleton cards with exactly one progress node. */
    @Test
    fun ac34LoadingPlaceholders() = windowTest(TestWindow.Desktop) {
        val gate = CompletableDeferred<Unit>().also { channelGate = it }
        setContent(content(TestWindow.Desktop))
        awaitTag(ChannelTags.Loading)
        onNodeWithTag(ChannelTags.HeaderPlaceholder).assertExists()
        assertEquals(1, onAllNodes(progress).fetchSemanticsNodes().size, "one progress node")
        onNode(hasContentDescription("Loading…")).assertExists()
        val placeholder = onNodeWithTag(ChannelTags.HeaderPlaceholder).getBoundsInRoot()
        gate.complete(Unit)
        awaitTag(ChannelTags.Header)
        val header = onNodeWithTag(ChannelTags.Header).getBoundsInRoot()
        assertEquals(placeholder.top, header.top, "content replaces the placeholder in the same slot")
        assertEquals(0, onAllNodes(progress).fetchSemanticsNodes().size)
    }

    /** AC-34: a header failure shows the full-area ErrorState; Retry reloads the channel. */
    @Test
    fun ac34HeaderFailure() = windowTest(TestWindow.Desktop) {
        fake.channelResult = AppResult.Failure(AppError.Network("offline"))
        setContent(content(TestWindow.Desktop))
        awaitNode(hasText("Retry"))
        onNodeWithTag(ChannelTags.Header).assertDoesNotExist()
        fake.channelResult = AppResult.Success(ChannelFixtures.details())
        onNode(hasText("Retry")).performClick()
        awaitTag(ChannelTags.Header)
    }

    /** AC-34: a tab failure is an inline ErrorState in that tab's grid; the other tabs are unaffected. */
    @Test
    fun ac34TabFailureIsInline() = windowTest(TestWindow.Desktop) {
        setContent(content(TestWindow.Desktop))
        awaitNode(hasText("Video 0"))
        fake.channelTabResult = AppResult.Failure(AppError.Network("offline"))
        onNodeWithTag(ChannelTags.tab(ChannelTab.Shorts)).performClick()
        awaitNode(hasText("Retry") and hasAnyAncestor(hasTestTag(ChannelTags.grid(ChannelTab.Shorts))))
        onNodeWithTag(ChannelTags.Header).assertExists()
        onNodeWithTag(ChannelTags.tab(ChannelTab.Videos)).performClick()
        awaitNode(hasText("Video 0"))
        assertTrue(onAllNodes(hasText("Retry")).fetchSemanticsNodes().isEmpty(), "Videos tab unaffected")
    }

    /** AC-38 (TV): header, banner, tabs and grid lie inside the overscan contentPadding (48 × 27 dp). */
    @Test
    fun ac38TvOverscan() = windowTest(TestWindow.Tv) {
        setContent(content(TestWindow.Tv))
        awaitNode(hasText("Video 0"))
        val window = onNode(isRoot()).getBoundsInRoot()
        listOf(ChannelTags.Header, ChannelTags.Banner, ChannelTags.Tabs).forEach {
            val bounds = onNodeWithTag(it).getBoundsInRoot()
            assertTrue(bounds.left >= 48.dp && bounds.top >= 27.dp, "$it inside the start/top overscan")
            assertTrue(bounds.right <= window.right - 48.dp, "$it inside the end overscan")
        }
        // The overscan once (TV spacing audit: it was doubled, 96/54dp): the header starts on the safe area.
        val header = onNodeWithTag(ChannelTags.Header).getBoundsInRoot()
        assertEquals(48f, header.left.value, 0.5f, "header start")
        assertEquals(27f, header.top.value, 0.5f, "header top")
        // designsystem-v2 §3.5a: the grid scrolls up to the screen edges; its cards sit inside the safe area.
        val grid = onNodeWithTag(ChannelTags.grid(ChannelTab.Videos)).getBoundsInRoot()
        assertEquals(window.left, grid.left, "grid edge to edge (start)")
        assertEquals(window.right, grid.right, "grid edge to edge (end)")
        assertEquals(window.bottom, grid.bottom, "grid edge to edge (bottom)")
        val card = onNode(hasContentDescription("Video 0", substring = true)).getBoundsInRoot()
        assertEquals(48f, card.left.value, 0.5f, "first card on the start safe area")
    }

    /** AC-39: channel grid cards keep the card semantics (Role.Button and a content description). */
    @Test
    fun ac39CardSemantics() = windowTest(TestWindow.Desktop) {
        setContent(content(TestWindow.Desktop))
        awaitNode(hasText("Video 0"))
        onNode(hasContentDescription("Video 0", substring = true))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
    }
}
