package tv.telvy.feature.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import kotlinx.coroutines.CompletableDeferred
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.input.InputMode
import tv.telvy.core.designsystem.input.LocalInputMode
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.SearchFilter
import tv.telvy.data.youtube.api.SearchResult
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.feature.search.voice.NoVoiceInput
import tv.telvy.feature.search.voice.VoiceEvent
import tv.telvy.feature.search.voice.VoiceInput
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** screens-restyle AC-25…AC-30, AC-39, AC-40 (Search, S2). AC-26/AC-31 also run in [SearchScreenTest]. */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion, plus helpers.
class SearchRestyleTest {
    private val previous = Locale.getDefault()
    private val fake = FakeYouTubeSource().apply {
        searchResult = searchResult((1..4).map { videoItem(it) })
        searchSuggestionsResult = AppResult.Success(listOf("cat videos"))
    }

    /** Lets a test hold the first-page search request (loading state of AC-29). */
    private var searchGate: CompletableDeferred<Unit>? = null
    private val source = object : YouTubeSource by fake {
        override suspend fun search(query: String, filter: SearchFilter, page: PageToken?): AppResult<SearchResult> {
            searchGate?.await()
            return fake.search(query, filter, page)
        }
    }
    private val history = InMemoryHistory().apply { entries.value = listOf("cat food", "dogs") }

    private fun runComposeUiTest(width: Int, height: Int, block: ComposeUiTest.() -> Unit) =
        runDesktopComposeUiTest(width, height) { block() }

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    @Suppress("LongParameterList") // Window, voice input, input mode and a focus-manager probe.
    private fun ComposeUiTest.search(
        deviceType: DeviceType,
        width: Int,
        height: Int,
        voice: VoiceInput = NoVoiceInput,
        mode: () -> InputMode? = { null },
        onFocusManager: (FocusManager) -> Unit = {},
    ): SearchViewModel {
        val viewModel = SearchViewModel(source, history, InMemorySettings(), voice, SearchRequests())
        setContent {
            Box(Modifier.requiredSize(width.dp, height.dp)) {
                TelvyRoot(deviceType = deviceType) {
                    onFocusManager(LocalFocusManager.current)
                    WithMode(
                        mode()
                    ) { SearchScreen(viewModel, onOpenVideo = {}, onOpenChannel = {}, onOpenPlaylist = {}) }
                }
            }
        }
        waitUntil { exists(SearchTags.history("dogs")) }
        waitForIdle()
        return viewModel
    }

    @Composable
    private fun WithMode(mode: InputMode?, content: @Composable () -> Unit) {
        if (mode == null) content() else CompositionLocalProvider(LocalInputMode provides mode, content = content)
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.submit(text: String) {
        onNodeWithTag(SearchTags.FIELD).performTextInput(text)
        waitUntil(timeoutMillis = 3_000) { exists(SearchTags.suggestion("cat videos")) }
        onNodeWithTag(SearchTags.FIELD).requestFocus()
        press(Key.Enter)
        waitForIdle()
    }

    /** Pixels of the root image inside [rect] grown by [pad] (focus rings are drawn outside the node bounds). */
    private fun ComposeUiTest.region(rect: DpRect, pad: Dp = 16.dp): List<Int> {
        val map = onRoot().captureToImage().toPixelMap()
        val x0 = (rect.left - pad).value.toInt().coerceAtLeast(0)
        val y0 = (rect.top - pad).value.toInt().coerceAtLeast(0)
        val x1 = (rect.right + pad).value.toInt().coerceAtMost(map.width)
        val y1 = (rect.bottom + pad).value.toInt().coerceAtMost(map.height)
        return (y0 until y1).flatMap { y -> (x0 until x1).map { x -> map[x, y].hashCode() } }
    }

    /** AC-25: the field is 56 dp high on TV and 48 dp on Desktop and Phone. */
    @Test
    fun ac25FieldHeight() {
        listOf(
            Triple(DeviceType.Tv, 1920, 1080) to 56.dp,
            Triple(DeviceType.Desktop, 1280, 800) to 48.dp,
            Triple(DeviceType.Phone, 360, 640) to 48.dp
        ).forEach { (window, expected) ->
            runComposeUiTest(1920, 1080) {
                search(window.first, window.second, window.third)
                assertEquals(expected, onNodeWithTag(SearchTags.FIELD).getBoundsInRoot().height, "${window.first}")
            }
        }
    }

    /** AC-25: focused and unfocused fields render differently in Touch, Mouse and Remote modes (pixel check). */
    @Test
    fun ac25FocusVisibleInEveryInputMode() = runComposeUiTest(1920, 1080) {
        var mode by mutableStateOf(InputMode.Touch)
        lateinit var focusManager: FocusManager
        search(DeviceType.Phone, 360, 640, mode = { mode }, onFocusManager = { focusManager = it })
        val bounds = onNodeWithTag(SearchTags.FIELD).getBoundsInRoot()
        InputMode.entries.forEach { current ->
            mode = current
            runOnIdle { focusManager.clearFocus(force = true) }
            waitForIdle()
            val unfocused = region(bounds)
            onNodeWithTag(SearchTags.FIELD).requestFocus()
            waitForIdle()
            onNodeWithTag(SearchTags.FIELD).assertIsFocused()
            assertFalse(unfocused == region(bounds), "$current: focused differs from unfocused")
        }
    }

    /**
     * AC-27: the mic is a round TelvyIconButton (Role.Button, `search_voice_button` description, same tag), and in
     * Remote mode it shows the focus ring.
     */
    @Test
    fun ac27MicIsRoundIconButtonWithRing() = runComposeUiTest(1920, 1080) {
        search(DeviceType.Tv, 1920, 1080, voice = FakeVoiceInput(), mode = { InputMode.Remote })
        val mic = onNodeWithTag(SearchTags.VOICE_BUTTON)
        mic.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        onNode(hasTestTag(SearchTags.VOICE_BUTTON) and hasContentDescription("Voice search")).assertExists()
        val bounds = mic.getBoundsInRoot()
        assertEquals(bounds.width, bounds.height, "circular button bounds")
        assertEquals(48.dp, bounds.width)
        val unfocused = region(bounds)
        press(Key.DirectionRight)
        mic.assertIsFocused()
        assertFalse(unfocused == region(bounds), "focus ring drawn in Remote mode")
    }

    /**
     * AC-28: a history entry has the History icon and a separate remove target to its right, reached with Right
     * (and Left returns to the row); a suggestion entry has the Search icon and no remove target.
     */
    @Test
    fun ac28HistoryAndSuggestionEntries() = runComposeUiTest(1920, 1080) {
        search(DeviceType.Tv, 1920, 1080)
        onNodeWithTag(SearchTags.FIELD).performTextInput("cat")
        waitUntil(timeoutMillis = 3_000) { exists(SearchTags.suggestion("cat videos")) }

        val inHistory = hasAnyAncestor(hasTestTag(SearchTags.history("cat food")))
        onNode(hasTestTag(SearchTags.HISTORY_ICON) and inHistory, useUnmergedTree = true).assertExists()
        val row = onNodeWithTag(SearchTags.history("cat food")).getBoundsInRoot()
        val remove = onNodeWithTag(SearchTags.remove("cat food")).getBoundsInRoot()
        assertTrue(remove.left > (row.left + row.right) / 2, "remove target on the right of the row")
        onNodeWithTag(SearchTags.history("cat food")).requestFocus()
        press(Key.DirectionRight)
        onNodeWithTag(SearchTags.remove("cat food")).assertIsFocused()
        press(Key.DirectionLeft)
        onNodeWithTag(SearchTags.history("cat food")).assertIsFocused()

        val inSuggestion = hasAnyAncestor(hasTestTag(SearchTags.suggestion("cat videos")))
        onNode(hasTestTag(SearchTags.SUGGESTION_ICON) and inSuggestion, useUnmergedTree = true).assertExists()
        onNode(hasTestTag(SearchTags.HISTORY_ICON) and inSuggestion, useUnmergedTree = true).assertDoesNotExist()
        assertTrue(onAllNodes(hasClickAction() and inSuggestion).fetchSemanticsNodes().isEmpty(), "no remove target")
        onNodeWithTag(SearchTags.suggestion("cat videos"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
    }

    /** AC-29: loading shows the skeleton grid with one progress node. */
    @Test
    fun ac29LoadingSkeletons() = runComposeUiTest(1920, 1080) {
        val gate = CompletableDeferred<Unit>().also { searchGate = it }
        search(DeviceType.Desktop, 1280, 800)
        submit("cat")
        waitUntil { exists(SearchTags.RESULTS) }
        val progress = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo) and
            hasAnyAncestor(hasTestTag(SearchTags.RESULTS))
        assertEquals(1, onAllNodes(progress).fetchSemanticsNodes().size)
        onNode(hasContentDescription("Loading…") and hasAnyAncestor(hasTestTag(SearchTags.RESULTS))).assertExists()
        gate.complete(Unit)
        waitUntil { exists(SearchTags.result(itemKey(videoItem(1)))) }
        assertEquals(0, onAllNodes(progress).fetchSemanticsNodes().size)
    }

    /** AC-29: "no results" is the P1 EmptyState with `search_no_results`. */
    @Test
    fun ac29NoResultsEmptyState() = runComposeUiTest(1920, 1080) {
        fake.searchResult = searchResult(emptyList())
        search(DeviceType.Desktop, 1280, 800)
        submit("cat")
        waitUntil { exists(SearchTags.NO_RESULTS) }
        onNode(hasText("Nothing found") and hasAnyAncestor(hasTestTag(SearchTags.NO_RESULTS))).assertExists()
    }

    /** AC-29: a failure is the P1 ErrorState; its Retry calls `retry()` (a new search request). */
    @Test
    fun ac29FailureErrorStateRetries() = runComposeUiTest(1920, 1080) {
        fake.searchResult = AppResult.Failure(AppError.Network("offline"))
        search(DeviceType.Desktop, 1280, 800)
        submit("cat")
        waitUntil { onAllNodes(hasText("Retry")).fetchSemanticsNodes().isNotEmpty() }
        val before = fake.calls.count { it.startsWith("search(") }
        fake.searchResult = searchResult(listOf(videoItem(1)))
        onNode(hasText("Retry")).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { exists(SearchTags.result(itemKey(videoItem(1)))) }
        assertEquals(before + 1, fake.calls.count { it.startsWith("search(") })
    }

    /** AC-30: level changes redraw the indicator without recomposing the panel. */
    @Test
    fun ac30LevelIsDrawPhaseOnly() = runComposeUiTest(1920, 1080) {
        val viewModel = SearchViewModel(source, history, InMemorySettings(), FakeVoiceInput(), SearchRequests())
        var level by mutableFloatStateOf(0.1f)
        var compositions = 0
        setContent {
            Box(Modifier.requiredSize(800.dp, 400.dp)) {
                TelvyRoot(deviceType = DeviceType.Desktop) {
                    VoicePanelContent(
                        kind = VoiceUiState.Listening(partial = "", level = 0f),
                        level = { level },
                        viewModel = viewModel,
                        onCompose = { compositions++ },
                    )
                }
            }
        }
        waitForIdle()
        val bar = onNodeWithTag(SearchTags.VOICE_LEVEL)
        val first = bar.captureToImage().toPixelMap().let { m -> (0 until m.width).map { m[it, m.height / 2] } }
        val start = compositions
        listOf(0.4f, 0.7f, 0.9f).forEach {
            level = it
            waitForIdle()
        }
        val last = bar.captureToImage().toPixelMap().let { m -> (0 until m.width).map { m[it, m.height / 2] } }
        assertEquals(start, compositions, "no recomposition for level changes")
        assertFalse(first == last, "the indicator follows the level")
    }

    /** AC-30 (wiring): level events of a running session reach the panel without recomposing its content. */
    @Test
    fun ac30ScreenLevelEventsKeepPanel() = runComposeUiTest(1920, 1080) {
        val voice = FakeVoiceInput()
        val viewModel = SearchViewModel(source, history, InMemorySettings(), voice, SearchRequests())
        var compositions = 0
        val hook: () -> Unit = { compositions++ }
        setContent {
            Box(Modifier.requiredSize(800.dp, 400.dp)) {
                TelvyRoot(deviceType = DeviceType.Desktop) {
                    val state by viewModel.state.collectAsState()
                    VoicePanel(state, viewModel, onCompose = hook)
                }
            }
        }
        viewModel.startVoice()
        waitUntil { exists(SearchTags.VOICE_PANEL) }
        val start = compositions
        listOf(0.2f, 0.5f, 0.8f).forEach { value ->
            voice.send(VoiceEvent.Level(value))
            waitUntil { (viewModel.state.value.voice as? VoiceUiState.Listening)?.level == value }
            waitForIdle()
        }
        assertEquals(start, compositions)
    }

    /** AC-39: search result cards keep the card semantics (Role.Button, content description with the title). */
    @Test
    fun ac39ResultCardSemantics() = runComposeUiTest(1920, 1080) {
        fake.searchResult = searchResult(listOf(videoItem(1), playlistItem()))
        search(DeviceType.Desktop, 1280, 800)
        submit("cat")
        waitUntil { exists(SearchTags.result(itemKey(videoItem(1)))) }
        listOf(itemKey(videoItem(1)), itemKey(playlistItem())).forEach { key ->
            onNodeWithTag(SearchTags.result(key))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
        }
    }

    /**
     * TV spacing audit (screens-restyle §3.6, §3.1a): in the TV content area beside the rail (888×540dp) the
     * results are a two-column grid (it was one 448dp column), 40dp (≥ the glow bleed) after the history pane, and
     * run to the bottom screen edge; the field sits on the 48/27dp safe area, once.
     */
    @Test
    fun tvResultsAreATwoColumnGridBesideTheHistoryPane() = runComposeUiTest(888, 540) {
        search(DeviceType.Tv, 888, 540)
        submit("cat")
        val first = SearchTags.result(itemKey(videoItem(1)))
        waitUntil { exists(first) }
        val a = onNodeWithTag(first).getBoundsInRoot()
        val b = onNodeWithTag(SearchTags.result(itemKey(videoItem(2)))).getBoundsInRoot()
        assertEquals(a.top, b.top, "two results side by side")
        assertTrue(b.left > a.right, "two columns: $a, $b")
        val entries = onNodeWithTag(SearchTags.ENTRIES).getBoundsInRoot()
        assertEquals(40f, (a.left - entries.right).value, 0.5f, "pane gap")
        assertTrue(b.right <= (888 - 48).dp, "results inside the end safe area: $b")
        val results = onNodeWithTag(SearchTags.RESULTS).getBoundsInRoot()
        assertEquals(540f, results.bottom.value, 0.5f, "to the bottom edge")
        val field = onNodeWithTag(SearchTags.FIELD).getBoundsInRoot()
        assertEquals(48f, field.left.value, 0.5f, "field start")
        assertEquals(27f, field.top.value, 0.5f, "field top")
    }

    private fun playlistItem() = ContentItem.PlaylistItem(Playlist(PlaylistId("PLcats"), "Cat playlist", null, 4))
}
