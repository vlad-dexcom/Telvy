package tv.telvy.feature.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** video-card-menu AC-11, AC-12, AC-13, AC-14, AC-15 on Library (§3.3). */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion, plus helpers.
class LibraryCardMenuScreenTest {
    private val previous = Locale.getDefault()
    private val local = FakeLocalWatchHistory()
    private val source = FakeYouTubeSource()
    private val openedVideos = mutableListOf<VideoId>()
    private val openedChannels = mutableListOf<ChannelId>()
    private val focusable = SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused)

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private fun ComposeUiTest.library(
        auth: TestAuthRepository,
        device: DeviceType = DeviceType.Tv,
        width: Int = 1920,
        height: Int = 1080,
    ): LibraryViewModel {
        val viewModel = LibraryViewModel(ScriptedYouTube(auth), auth, local, source)
        setContent {
            Box(Modifier.requiredSize(width.dp, height.dp)) {
                TelvyRoot(deviceType = device) {
                    LibraryScreen(
                        viewModel,
                        onOpenVideo = { openedVideos += it },
                        onOpenChannel = { openedChannels += it },
                        onOpenPlaylist = {},
                        onSignIn = {},
                    )
                }
            }
        }
        waitForIdle()
        return viewModel
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.menuOpen() =
        onAllNodes(hasText("Go to channel") and focusable).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.holdOk() {
        onRoot().performKeyPress(KeyEvent(Key.DirectionCenter, KeyEventType.KeyDown))
        mainClock.advanceTimeBy(LongPress)
        onRoot().performKeyPress(KeyEvent(Key.DirectionCenter, KeyEventType.KeyUp))
        waitForIdle()
    }

    /** Held OK on the section's first video card opens the menu with Go to channel; Back returns to the card. */
    private fun ComposeUiTest.menuOn(id: VideoId) {
        val tag = LibraryTags.videoCard(id)
        waitUntil(timeoutMillis = 5_000) { exists(tag) }
        onNodeWithTag(tag).performSemanticsAction(SemanticsActions.RequestFocus)
        waitForIdle()
        holdOk()
        assertTrue(menuOpen(), id.value)
        onNode(hasText("Go to channel") and focusable).assertIsFocused()
        press(Key.Back)
        assertTrue(!menuOpen())
        onNodeWithTag(tag).assertIsFocused()
    }

    /** AC-11, AC-15: every account section's video cards; channel cards of the row have no menu. */
    @Test
    fun ac11TvAccountSections() = runDesktopComposeUiTest(1920, 1080) {
        val auth = TestAuthRepository(accounts = listOf(accountA), active = accountA)
        val vm = library(auth)
        menuOn(videoId(1, "as"))
        val labels = onNodeWithTag(LibraryTags.channelCard(channel(1).id)).fetchSemanticsNode().config
            .getOrElseNullable(SemanticsActions.CustomActions) { null }.orEmpty().map { it.label }
        assertTrue("Go to channel" !in labels)
        listOf(
            LibrarySection.History to "ah",
            LibrarySection.WatchLater to "aW",
            LibrarySection.Liked to "aL",
        ).forEach { (section, prefix) ->
            runOnIdle { vm.select(section) }
            menuOn(videoId(1, prefix))
        }
        // A section change closes the open menu.
        holdOk()
        assertTrue(menuOpen())
        runOnIdle { vm.select(LibrarySection.History) }
        waitUntil { !menuOpen() }
    }

    /** AC-11 (guest local History), AC-14: Go to channel opens the entry's channel (no lookup, ID known). */
    @Test
    fun ac11GuestHistoryAndAc14() = runDesktopComposeUiTest(1920, 1080) {
        runBlocking { local.put(HistoryOwner.Guest, localEntry(1, 300.seconds)) }
        library(TestAuthRepository())
        menuOn(videoId(1))
        holdOk()
        press(Key.DirectionCenter)
        waitUntil { openedChannels.isNotEmpty() }
        assertEquals(listOf(fixtureChannel.id), openedChannels)
        assertTrue(source.calls.none { it.startsWith("videoDetails") })
    }

    /** AC-12 (Phone) and AC-13 (Desktop). */
    @Test
    fun ac12PhoneAndAc13Desktop() {
        runBlocking { local.put(HistoryOwner.Guest, localEntry(1, 300.seconds)) }
        runDesktopComposeUiTest(360, 640) {
            library(TestAuthRepository(), DeviceType.Phone, 360, 640)
            val tag = LibraryTags.videoCard(videoId(1))
            waitUntil(timeoutMillis = 5_000) { exists(tag) }
            onNodeWithTag(tag).performTouchInput { longClick() }
            waitForIdle()
            assertTrue(menuOpen())
            press(Key.Back)
            onNodeWithTag(tag).performTouchInput { click() }
            waitForIdle()
            assertEquals(listOf(videoId(1)), openedVideos)
        }
        runDesktopComposeUiTest(1280, 800) {
            library(TestAuthRepository(), DeviceType.Desktop, 1280, 800)
            val tag = LibraryTags.videoCard(videoId(1))
            waitUntil(timeoutMillis = 5_000) { exists(tag) }
            onNodeWithTag(tag).performMouseInput { rightClick() }
            waitForIdle()
            assertTrue(menuOpen())
            press(Key.Escape)
            onNodeWithTag(tag).assertIsFocused()
            onRoot().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F10) } }
            waitForIdle()
            assertTrue(menuOpen())
        }
    }

    private companion object {
        const val LongPress = 1_000L
    }
}
