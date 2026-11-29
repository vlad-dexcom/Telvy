package tv.telvy.feature.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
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
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.SearchFilter
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion, plus helpers.
class SearchScreenTest {
    private val previous = Locale.getDefault()
    private val channel = ContentItem.ChannelItem(
        Channel(ChannelId("UC" + "d".repeat(22)), "Cat Channel", emptyList(), 1_000),
        description = "All about cats",
        videoCount = 3,
    )
    private val playlist = ContentItem.PlaylistItem(
        Playlist(PlaylistId("PLcats"), "Cat playlist", ChannelRef(channel.channel.id, "Cat Channel"), 4),
    )
    private val source = FakeYouTubeSource().apply {
        searchResult = searchResult(listOf(videoItem(1), channel, playlist))
        searchSuggestionsResult = AppResult.Success(listOf("cat videos"))
    }
    private val history = InMemoryHistory().apply { entries.value = listOf("cat food", "dogs") }
    private val opened = mutableListOf<String>()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private fun ComposeUiTest.search(deviceType: DeviceType, width: Int, height: Int) {
        val viewModel = SearchViewModel(source, history, InMemorySettings())
        setContent {
            Box(Modifier.requiredSize(width.dp, height.dp)) {
                TelvyRoot(deviceType = deviceType) {
                    SearchScreen(
                        viewModel,
                        onOpenVideo = { opened += "video:${it.value}" },
                        onOpenChannel = { opened += "channel:${it.value}" },
                        onOpenPlaylist = { opened += "playlist:${it.value}" },
                    )
                }
            }
        }
        waitUntil { exists(SearchTags.history("dogs")) }
        waitForIdle()
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.typeAndSubmit(text: String, awaitResults: Boolean = true) {
        onNodeWithTag(SearchTags.FIELD).performTextInput(text)
        waitUntil(timeoutMillis = 3_000) { exists(SearchTags.suggestion("cat videos")) }
        press(Key.Enter)
        if (awaitResults) waitUntil { exists(SearchTags.RESULTS) }
        waitForIdle()
    }

    private fun ComposeUiTest.click(tag: String) {
        onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
    }

    private val videoTag = SearchTags.result(itemKey(videoItem(1)))
    private val channelTag = SearchTags.result(itemKey(channel))
    private val playlistTag = SearchTags.result(itemKey(playlist))

    /**
     * AC-21 (TV): the field has initial focus, Enter submits, Down goes history/suggestions → filter chips →
     * results; results render video, channel and playlist cards whose clicks call the matching callback.
     */
    @Test
    fun ac21TvFocusOrderSubmitAndResults() = runComposeUiTest {
        search(DeviceType.Tv, 1920, 1080)
        onNodeWithTag(SearchTags.FIELD).assertIsFocused()
        typeAndSubmit("cat")
        assertEquals("search(cat, All, false)", source.calls.last { it.startsWith("search(") })
        waitUntil { exists(SearchTags.history("cat")) }

        onNodeWithTag(SearchTags.FIELD).requestFocus()
        press(Key.DirectionDown)
        onNodeWithTag(SearchTags.history("cat")).assertIsFocused()
        press(Key.DirectionDown)
        onNodeWithTag(SearchTags.history("cat food")).assertIsFocused()
        press(Key.DirectionDown)
        onNodeWithTag(SearchTags.CLEAR_HISTORY).assertIsFocused()
        press(Key.DirectionDown)
        onNodeWithTag(SearchTags.filter(SearchFilter.All)).assertIsFocused()
        press(Key.DirectionDown)
        onNodeWithTag(videoTag).assertIsFocused()
        press(Key.Enter)
        assertEquals(listOf("video:v0000000001"), opened)

        click(channelTag)
        click(playlistTag)
        assertEquals(
            listOf("video:v0000000001", "channel:${channel.channel.id.value}", "playlist:PLcats"),
            opened,
        )

        click(SearchTags.filter(SearchFilter.Playlists))
        waitUntil { source.calls.last() == "search(cat, Playlists, false)" }
    }

    /** AC-21: a history entry offers remove (localized description), and "Clear history" empties the list. */
    @Test
    fun ac21RemoveAndClearHistory() = runComposeUiTest {
        search(DeviceType.Desktop, 1280, 800)
        onNode(hasContentDescription("Remove dogs from history")).assertExists()
        click(SearchTags.remove("dogs"))
        waitUntil { !exists(SearchTags.history("dogs")) }
        assertEquals(listOf("cat food"), history.entries.value)

        click(SearchTags.CLEAR_HISTORY)
        waitUntil { !exists(SearchTags.history("cat food")) }
        assertTrue(history.entries.value.isEmpty())
        onNodeWithTag(SearchTags.CLEAR_HISTORY).assertDoesNotExist()
    }

    /** AC-49 (Desktop): field with initial focus, two columns (entries left, results right) after submit. */
    @Test
    fun ac49DesktopTwoColumns() = runComposeUiTest {
        search(DeviceType.Desktop, 1280, 800)
        onNodeWithTag(SearchTags.FIELD).assertIsFocused()
        typeAndSubmit("cat")
        val entries = onNodeWithTag(SearchTags.ENTRIES).fetchSemanticsNode().boundsInRoot
        val results = onNodeWithTag(SearchTags.RESULTS).fetchSemanticsNode().boundsInRoot
        assertTrue(entries.right <= results.left, "entries left of results")
    }

    /**
     * AC-49 (Phone compact): no initial focus; the history list is replaced by results after submit. AC-19 (UI): the
     * correction reads "Did you mean …?" and selecting it submits the corrected text.
     */
    @Test
    fun ac49PhoneResultsReplaceListAndCorrection() = runComposeUiTest {
        source.searchResult = searchResult(listOf(videoItem(1)), suggestion = "cats", isCorrected = false)
        search(DeviceType.Phone, 360, 640)
        onNodeWithTag(SearchTags.FIELD).assertIsNotFocused()
        onNodeWithTag(SearchTags.ENTRIES).assertExists()
        onNodeWithTag(SearchTags.FIELD).requestFocus()
        typeAndSubmit("cat")
        onNodeWithTag(SearchTags.ENTRIES).assertDoesNotExist()
        onNode(hasText("Did you mean cats?")).assertExists()

        source.searchResult = searchResult(listOf(videoItem(1)), suggestion = "cats", isCorrected = true)
        click(SearchTags.CORRECTION)
        waitUntil { source.calls.last() == "search(cats, All, false)" }
        waitUntil { onAllNodes(hasText("Showing results for cats")).fetchSemanticsNodes().isNotEmpty() }
    }

    /**
     * AC-21 (compact Desktop, review): Down from the field goes to what is composed below it: the history before a
     * submit, the filter chips after it (the history list is not composed then). Down from the last entry, with no
     * chips composed, does not crash or leave the list.
     */
    @Test
    fun ac21CompactDownFollowsComposedContent() = runComposeUiTest {
        search(DeviceType.Desktop, 500, 800)
        onNodeWithTag(SearchTags.FIELD).assertIsFocused()
        press(Key.DirectionDown)
        onNodeWithTag(SearchTags.history("cat food")).assertIsFocused()
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        onNodeWithTag(SearchTags.CLEAR_HISTORY).assertIsFocused()
        press(Key.DirectionDown)
        onNodeWithTag(SearchTags.CLEAR_HISTORY).assertIsFocused()

        onNodeWithTag(SearchTags.FIELD).requestFocus()
        typeAndSubmit("cat")
        onNodeWithTag(SearchTags.ENTRIES).assertDoesNotExist()
        onNodeWithTag(SearchTags.FIELD).requestFocus()
        press(Key.DirectionDown)
        onNodeWithTag(SearchTags.filter(SearchFilter.All)).assertIsFocused()
        press(Key.DirectionDown)
        onNodeWithTag(videoTag).assertIsFocused()
    }

    /** Submitting a query with no results shows the localized empty message. */
    @Test
    fun noResultsMessage() = runComposeUiTest {
        source.searchResult = searchResult(emptyList())
        search(DeviceType.Desktop, 1280, 800)
        typeAndSubmit("cat", awaitResults = false)
        waitUntil { exists(SearchTags.NO_RESULTS) }
        onNode(hasText("Nothing found")).assertExists()
    }
}
