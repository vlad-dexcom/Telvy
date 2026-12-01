package tv.telvy.feature.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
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
import tv.telvy.feature.search.voice.MicPermission
import tv.telvy.feature.search.voice.MicPermissionResult
import tv.telvy.feature.search.voice.NoVoiceInput
import tv.telvy.feature.search.voice.VoiceError
import tv.telvy.feature.search.voice.VoiceEvent
import tv.telvy.feature.search.voice.VoiceInput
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

    private fun ComposeUiTest.search(
        deviceType: DeviceType,
        width: Int,
        height: Int,
        voice: VoiceInput = NoVoiceInput,
        shown: State<Boolean> = mutableStateOf(true),
    ) {
        val viewModel = SearchViewModel(source, history, InMemorySettings(), voice, SearchRequests())
        setContent {
            Box(Modifier.requiredSize(width.dp, height.dp)) {
                TelvyRoot(deviceType = deviceType) {
                    if (shown.value) {
                        SearchScreen(
                            viewModel,
                            onOpenVideo = { opened += "video:${it.value}" },
                            onOpenChannel = { opened += "channel:${it.value}" },
                            onOpenPlaylist = { opened += "playlist:${it.value}" },
                        )
                    }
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
     * screens-restyle AC-26/AC-31: unchanged on the restyled screen.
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

    /**
     * AC-21: a history entry offers remove (localized description), and "Clear history" empties the list
     * (screens-restyle AC-26).
     */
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

    /**
     * AC-49 (Desktop): field with initial focus, two columns (entries left, results right) after submit
     * (screens-restyle AC-31).
     */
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
     * correction reads "Did you mean …?" and selecting it submits the corrected text (screens-restyle AC-31; the
     * correction is now a TelvyNotice whose action keeps the tag and behaviour, §3.6).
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

    /** voice-search AC-1 (UI): no mic button for NoVoiceInput or an unavailable input; shown for an available one. */
    @Test
    fun voiceAc1MicButtonFollowsAvailability() = runComposeUiTest {
        search(DeviceType.Tv, 1920, 1080, voice = FakeVoiceInput(available = false))
        onNodeWithTag(SearchTags.VOICE_BUTTON).assertDoesNotExist()
    }

    /** voice-search AC-1 (UI): an available input shows the mic button with its localized description. */
    @Test
    fun voiceAc1MicButtonShownWhenAvailable() = runComposeUiTest {
        search(DeviceType.Phone, 360, 640, voice = FakeVoiceInput())
        onNodeWithTag(SearchTags.VOICE_BUTTON).assertExists()
        onNode(hasContentDescription("Voice search")).assertExists()
    }

    /**
     * voice-search AC-10 (TV): Right from the focused field goes to the mic, Enter starts listening, the panel's
     * Cancel has focus, partial text shows in the field; AC-7 (UI): Back cancels, restores the text and focus
     * returns to the mic button. screens-restyle AC-26: unchanged with the TelvyIconButton mic and notice panel.
     */
    @Test
    fun voiceAc10TvFocusAndAc7BackCancels() = runComposeUiTest {
        val voice = FakeVoiceInput()
        search(DeviceType.Tv, 1920, 1080, voice = voice)
        onNodeWithTag(SearchTags.FIELD).assertIsFocused()
        press(Key.DirectionRight)
        onNodeWithTag(SearchTags.VOICE_BUTTON).assertIsFocused()
        press(Key.Enter)
        waitUntil { exists(SearchTags.VOICE_PANEL) }
        onNode(hasText("Listening…")).assertExists()
        onNodeWithTag(SearchTags.VOICE_CANCEL).assertIsFocused()
        assertEquals(1, voice.listens)
        voice.send(VoiceEvent.Partial("spoken"))
        waitUntil { onAllNodes(hasText("spoken")).fetchSemanticsNodes().isNotEmpty() }

        press(Key.Back)
        waitUntil { !exists(SearchTags.VOICE_PANEL) }
        assertEquals(1, voice.cancellations)
        onNode(hasText("spoken")).assertDoesNotExist()
        onNodeWithTag(SearchTags.VOICE_BUTTON).assertIsFocused()
    }

    /**
     * voice-search AC-10 (Desktop): no mic button and no panel are composed for NoVoiceInput (screens-restyle
     * AC-26).
     */
    @Test
    fun voiceAc10DesktopHasNoMic() = runComposeUiTest {
        search(DeviceType.Desktop, 1280, 800)
        onNodeWithTag(SearchTags.VOICE_BUTTON).assertDoesNotExist()
        onNodeWithTag(SearchTags.VOICE_PANEL).assertDoesNotExist()
    }

    /** voice-search AC-7 (UI): leaving Search cancels a running session. */
    @Test
    fun voiceAc7LeavingSearchCancels() = runComposeUiTest {
        val voice = FakeVoiceInput()
        val shown = mutableStateOf(true)
        search(DeviceType.Desktop, 1280, 800, voice = voice, shown = shown)
        click(SearchTags.VOICE_BUTTON)
        waitUntil { exists(SearchTags.VOICE_PANEL) }
        shown.value = false
        waitForIdle()
        waitUntil { voice.cancellations == 1 }
    }

    /**
     * voice-search §3.2 panels (AC-2, AC-3, AC-6 UI): rationale with Continue, the blocked panel with Open settings,
     * a failure with Retry, the denied message; Cancel dismisses a panel.
     */
    @Test
    fun voicePanels() = runComposeUiTest {
        val voice = FakeVoiceInput(permission = MicPermission.NotGrantedShowRationale)
        search(DeviceType.Desktop, 1280, 800, voice = voice)
        click(SearchTags.VOICE_BUTTON)
        waitUntil { exists(SearchTags.VOICE_CONTINUE) }
        onNode(hasText("Telvy needs the microphone", substring = true)).assertExists()
        click(SearchTags.VOICE_CANCEL)
        waitUntil { !exists(SearchTags.VOICE_PANEL) }
        assertEquals(0, voice.requests)

        voice.requestResult = MicPermissionResult.Denied
        click(SearchTags.VOICE_BUTTON)
        click(SearchTags.VOICE_CONTINUE)
        waitUntil { exists(SearchTags.VOICE_DENIED) }
        onNode(hasText("Voice search needs microphone access")).assertExists()

        voice.requestResult = MicPermissionResult.Blocked
        click(SearchTags.VOICE_BUTTON)
        click(SearchTags.VOICE_CONTINUE)
        waitUntil { exists(SearchTags.VOICE_SETTINGS) }
        click(SearchTags.VOICE_SETTINGS)
        assertEquals(1, voice.calls.count { it == "settings" })
        click(SearchTags.VOICE_CANCEL)

        voice.permission = MicPermission.Granted
        click(SearchTags.VOICE_BUTTON)
        waitUntil { exists(SearchTags.VOICE_CANCEL) }
        voice.send(VoiceEvent.Failed(VoiceError.Network))
        waitUntil { exists(SearchTags.VOICE_RETRY) }
        onNode(hasText("Speech service is unreachable. Check the connection.")).assertExists()
        click(SearchTags.VOICE_RETRY)
        waitUntil { voice.listens == 2 }
    }
}
