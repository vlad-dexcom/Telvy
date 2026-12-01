package tv.telvy.feature.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.AdaptiveInfo
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.data.auth.AccountStatus
import tv.telvy.data.auth.AuthAccount
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion, plus helpers.
class LibraryScreenTest {
    private val previous = Locale.getDefault()
    private val local = FakeLocalWatchHistory()
    private val source = FakeYouTubeSource()
    private val openedVideos = mutableListOf<VideoId>()
    private val openedChannels = mutableListOf<ChannelId>()
    private val openedPlaylists = mutableListOf<PlaylistId>()
    private var signIns = 0
    private var showDetail by mutableStateOf(false)

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private fun signedIn() = TestAuthRepository(accounts = listOf(accountA), active = accountA)

    private fun ComposeUiTest.library(
        auth: TestAuthRepository,
        youtube: AuthenticatedYouTube,
        deviceType: DeviceType = DeviceType.Tv,
        width: Int = 1920,
        height: Int = 1080,
    ): LibraryViewModel {
        val viewModel = LibraryViewModel(youtube, auth, local, source)
        setContent {
            // A detail route replaces the screen and keeps its saved state, as a NavHost back stack entry does.
            val holder = rememberSaveableStateHolder()
            Box(Modifier.requiredSize(width.dp, height.dp)) {
                TelvyRoot(deviceType = deviceType) {
                    if (showDetail) {
                        BasicText("detail")
                    } else {
                        holder.SaveableStateProvider("library") {
                            LibraryScreen(
                                viewModel,
                                onOpenVideo = {
                                    openedVideos += it
                                    showDetail = true
                                },
                                onOpenChannel = { openedChannels += it },
                                onOpenPlaylist = { openedPlaylists += it },
                                onSignIn = { signIns++ },
                            )
                        }
                    }
                }
            }
        }
        waitForIdle()
        return viewModel
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.chip(section: LibrarySection) = onNodeWithTag(LibraryTags.chip(section))

    private fun ComposeUiTest.videoCard(id: VideoId) = onNodeWithTag(LibraryTags.videoCard(id))

    /** AC-21 (TV): chips focus/select on Enter only; Down enters the channel row, then the grid; Up returns. */
    @Test
    fun ac21TvChipsAndContentFocus() = runComposeUiTest {
        val auth = signedIn()
        val youtube = ScriptedYouTube(auth)
        library(auth, youtube)
        waitUntil { exists(LibraryTags.channelCard(channel(1).id)) }
        chip(LibrarySection.Subscriptions).assertIsFocused()
        val calls = youtube.calls.toList()

        press(Key.DirectionRight)
        chip(LibrarySection.History).assertIsFocused()
        press(Key.DirectionRight)
        chip(LibrarySection.WatchLater).assertIsFocused()
        press(Key.DirectionLeft)
        press(Key.DirectionLeft)
        chip(LibrarySection.Subscriptions).assertIsFocused()
        waitForIdle()
        assertEquals(calls, youtube.calls)

        press(Key.DirectionDown)
        onNodeWithTag(LibraryTags.channelCard(channel(1).id)).assertIsFocused()
        onNodeWithTag(LibraryTags.channelCard(channel(1).id)).assertIsFocused()
        press(Key.DirectionUp)
        chip(LibrarySection.Subscriptions).assertIsFocused()
        press(Key.DirectionDown)
        press(Key.Enter)
        assertEquals(listOf(channel(1).id), openedChannels)
        press(Key.DirectionDown)
        videoCard(videoId(1, "as")).assertIsFocused()
        press(Key.Enter)
        assertEquals(listOf(videoId(1, "as")), openedVideos)
        waitUntil { !exists(LibraryTags.SCREEN) }
    }

    /** AC-21 (TV): Enter on a chip selects its section; Down then enters its grid. */
    @Test
    fun ac21TvEnterSelectsSection() = runComposeUiTest {
        val auth = signedIn()
        val youtube = ScriptedYouTube(auth)
        val vm = library(auth, youtube)
        chip(LibrarySection.Subscriptions).assertIsFocused()
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        press(Key.Enter)
        assertEquals(LibrarySection.WatchLater, vm.state.value.selected)
        waitUntil { exists(LibraryTags.videoCard(videoId(1, "aW"))) }
        press(Key.DirectionDown)
        onNode(isFocused() and hasAnyAncestor(hasTestTag(LibraryTags.grid(LibrarySection.WatchLater)))).assertExists()
        press(Key.DirectionUp)
        chip(LibrarySection.WatchLater).assertIsFocused()
    }

    /** AC-22 (TV): a section's focused card and scroll survive switching sections and a detail route. */
    @Test
    fun ac22TvSectionStateRestored() = runComposeUiTest {
        val auth = signedIn()
        val youtube = ScriptedYouTube(auth).apply { feeds["history:null"] = feedPage(1..40, "ah") }
        library(auth, youtube)
        chip(LibrarySection.History).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { exists(LibraryTags.videoCard(videoId(5, "ah"))) }
        videoCard(videoId(5, "ah")).requestFocus()
        videoCard(videoId(5, "ah")).assertIsFocused()

        chip(LibrarySection.Liked).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { exists(LibraryTags.videoCard(videoId(1, "aL"))) }
        chip(LibrarySection.History).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { exists(LibraryTags.videoCard(videoId(5, "ah"))) }
        waitForIdle()
        videoCard(videoId(5, "ah")).assertIsFocused().assertIsDisplayed()

        press(Key.Enter)
        waitUntil { !exists(LibraryTags.SCREEN) }
        runOnIdle { showDetail = false }
        waitUntil { exists(LibraryTags.videoCard(videoId(5, "ah"))) }
        waitForIdle()
        videoCard(videoId(5, "ah")).assertIsFocused().assertIsDisplayed()
    }

    /** AC-23 (UI): guest Sign in buttons call onSignIn and are reachable with the D-pad on TV. */
    @Test
    fun ac23GuestSignInButtons() = runComposeUiTest {
        library(TestAuthRepository(), ScriptedYouTube(TestAuthRepository()))
        chip(LibrarySection.History).assertIsFocused()
        press(Key.DirectionUp)
        onNodeWithTag(LibraryTags.HEADER_SIGN_IN).assertIsFocused()
        press(Key.Enter)
        assertEquals(1, signIns)

        press(Key.DirectionDown)
        press(Key.DirectionLeft)
        chip(LibrarySection.Subscriptions).assertIsFocused()
        press(Key.Enter)
        onNode(hasText("Sign in to see your subscriptions.")).assertExists()
        press(Key.DirectionDown)
        val promptButton = onNode(hasText("Sign in") and hasAnyAncestor(hasTestTag(LibraryTags.PROMPT)))
        promptButton.assertIsFocused()
        press(Key.Enter)
        assertEquals(2, signIns)
    }

    /** AC-23 (UI): StorageUnavailable shows its message without a button; ReauthRequired shows "Sign in again". */
    @Test
    fun ac23StorageUnavailableAndSignInAgain() = runComposeUiTest {
        library(TestAuthRepository(loadState = AuthLoadState.StorageUnavailable), ScriptedYouTube(signedIn()))
        chip(LibrarySection.Liked).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        onNode(hasText("Signing in needs secure storage, which is not available on this device.")).assertExists()
        onNode(hasText("Sign in") and hasAnyAncestor(hasTestTag(LibraryTags.PROMPT))).assertDoesNotExist()
    }

    @Test
    fun ac23SignInAgainPrompt() = runComposeUiTest {
        val auth = signedIn().apply { accounts.value = listOf(AuthAccount(accountA, AccountStatus.ReauthRequired)) }
        library(auth, ScriptedYouTube(auth))
        onNode(hasText("Your sign-in has expired. Sign in again to see your library.")).assertExists()
        onNode(
            hasText("Sign in") and hasAnyAncestor(hasTestTag(LibraryTags.PROMPT))
        ).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, signIns)
    }

    /**
     * AC-23 / AC-19 (UI), screens-restyle AC-43: guest local History offers Clear history, reachable from the tabs;
     * it opens a TelvyDialog with focus on Cancel; Back and Cancel cancel and return focus to Clear history; Clear
     * clears once.
     */
    @Test
    fun ac19ScreensRestyleAc43ClearHistoryDialog() = runComposeUiTest {
        runBlocking { local.put(HistoryOwner.Guest, localEntry(1, 300.seconds)) }
        val vm = library(TestAuthRepository(), ScriptedYouTube(TestAuthRepository()))
        waitUntil { exists(LibraryTags.videoCard(videoId(1))) }
        // TV spacing audit (screens-restyle §3.8): spacing.m between Clear history and the grid (it touched it).
        val clear = onNodeWithTag(LibraryTags.CLEAR).getBoundsInRoot()
        val card = onNodeWithTag(LibraryTags.videoCard(videoId(1))).getBoundsInRoot()
        assertTrue(card.top - clear.bottom >= 16.dp, "Clear history → grid ${card.top - clear.bottom}")
        onNodeWithTag(LibraryTags.videoCard(videoId(1))).assert(
            SemanticsMatcher("watched") {
                it.config.getOrElse(
                    SemanticsProperties.ContentDescription
                ) { emptyList() }.any { d -> "Watched 50%" in d }
            },
        )
        press(Key.DirectionDown)
        onNodeWithTag(LibraryTags.CLEAR).assertIsFocused()
        press(Key.Enter)
        onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Clear watch history?")).assertExists()
        onNode(hasText("Clear the watch history on this device?")).assertExists()
        onNodeWithTag(LibraryTags.CLEAR_CANCEL).assertIsFocused()
        // Back cancels; focus returns to Clear history.
        press(Key.Back)
        assertFalse(vm.state.value.confirmingClear)
        onNodeWithTag(LibraryTags.CLEAR_CONFIRM).assertDoesNotExist()
        onNodeWithTag(LibraryTags.CLEAR).assertIsFocused()
        // Cancel cancels too.
        press(Key.Enter)
        onNodeWithTag(LibraryTags.CLEAR_CANCEL).assertIsFocused()
        press(Key.Enter)
        assertFalse(vm.state.value.confirmingClear)
        onNodeWithTag(LibraryTags.CLEAR).assertIsFocused()
        assertTrue(local.of(HistoryOwner.Guest).isNotEmpty())
        // Clear (after a deliberate Right) clears once.
        press(Key.Enter)
        press(Key.DirectionRight)
        onNodeWithTag(LibraryTags.CLEAR_CONFIRM).assertIsFocused()
        press(Key.Enter)
        waitUntil { exists(LibraryTags.EMPTY) }
        onNode(hasText("Nothing watched yet.")).assertExists()
        assertTrue(local.of(HistoryOwner.Guest).isEmpty())
        assertEquals(1, local.clears)
        onNodeWithTag(LibraryTags.CLEAR).assertDoesNotExist()
        // The button is gone: focus goes to the selected History tab.
        chip(LibrarySection.History).assertIsFocused()
    }

    /** screens-restyle AC-43: signed-in (account) history still has no clear action (library AC-19). */
    @Test
    fun screensRestyleAc43AccountHistoryHasNoClear() = runComposeUiTest {
        val auth = signedIn()
        val youtube = ScriptedYouTube(auth).apply { feeds["history:null"] = feedPage(1..3, "ah") }
        library(auth, youtube)
        chip(LibrarySection.History).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { exists(LibraryTags.videoCard(videoId(1, "ah"))) }
        onNodeWithTag(LibraryTags.CLEAR).assertDoesNotExist()
    }

    /**
     * screens-restyle AC-41: sections are TelvyTabs (Role.Tab + selected); Refresh is a trailing icon button with the
     * `action_refresh` description, reachable with Right from the last tab.
     */
    @Test
    fun screensRestyleAc41SectionTabsAndRefresh() = runComposeUiTest {
        val auth = signedIn()
        val youtube = ScriptedYouTube(auth)
        val vm = library(auth, youtube)
        LibrarySection.entries.forEach { section ->
            chip(section).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, section == vm.state.value.selected))
        }
        onNodeWithTag(LibraryTags.REFRESH).assert(hasContentDescription("Refresh"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        chip(LibrarySection.Subscriptions).assertIsFocused()
        repeat(LibrarySection.entries.size - 1) { press(Key.DirectionRight) }
        chip(LibrarySection.Liked).assertIsFocused()
        press(Key.DirectionRight)
        onNodeWithTag(LibraryTags.REFRESH).assertIsFocused()
        assertEquals(LibrarySection.Subscriptions, vm.state.value.selected, "focus never selects")
    }

    /**
     * screens-restyle AC-44: the prompt is the P1 EmptyState (sign-in icon, Sign in button) with its tag; the account
     * loading state is a skeleton (progress semantics, no "Loading…" text) with LibraryTags.LOADING.
     */
    @Test
    fun screensRestyleAc44PromptAndLoadingStates() = runComposeUiTest {
        val auth = TestAuthRepository(loadState = AuthLoadState.Loading)
        library(auth, ScriptedYouTube(auth))
        onNodeWithTag(LibraryTags.LOADING).assert(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo),
        )
        onNode(hasText("Loading…")).assertDoesNotExist()
        auth.finishLoading(accounts = emptyList(), active = null)
        waitUntil { exists(LibraryTags.CHIPS) }
        chip(LibrarySection.Subscriptions).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { exists(LibraryTags.PROMPT) }
        onNode(hasText("Sign in") and hasAnyAncestor(hasTestTag(LibraryTags.PROMPT))).assertExists()
    }

    private fun ComposeUiTest.assertLayout(deviceType: DeviceType, width: Int, height: Int, scrollableChips: Boolean) {
        val auth = signedIn()
        val youtube = ScriptedYouTube(auth).apply { feeds["history:null"] = feedPage(1..12, "ah") }
        library(auth, youtube, deviceType, width, height)
        chip(LibrarySection.History).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { exists(LibraryTags.videoCard(videoId(1, "ah"))) }
        // screens-restyle §3.3: TelvyTabs scroll only when they overflow.
        val range = onNodeWithTag(LibraryTags.CHIPS).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.HorizontalScrollAxisRange)
        assertEquals(scrollableChips, range != null && range.maxValue() > 0f, "$deviceType tab row scroll")
        val top = videoCard(videoId(1, "ah")).getBoundsInRoot().top
        val gridWidth = onNodeWithTag(
            LibraryTags.grid(LibrarySection.History)
        ).getBoundsInRoot().let { it.right - it.left }
        val columns = (1..12).count { n ->
            onAllNodes(hasTestTag(LibraryTags.videoCard(videoId(n, "ah")))).fetchSemanticsNodes().isNotEmpty() &&
                videoCard(videoId(n, "ah")).getBoundsInRoot().top == top
        }
        // The grid spans the screen; its cells sit inside the safe area (contentPadding, designsystem-v2 §3.5a).
        val info = AdaptiveInfo.of(deviceType, width.dp, height.dp)
        val inner = gridWidth - info.contentPadding.calculateLeftPadding(LayoutDirection.Ltr) -
            info.contentPadding.calculateRightPadding(LayoutDirection.Ltr)
        assertEquals(info.gridColumns(inner), columns, "$deviceType")
    }

    /** AC-25 (TV). */
    @Test
    fun ac25TvLayout() = runComposeUiTest { assertLayout(DeviceType.Tv, 1920, 1080, scrollableChips = false) }

    /** AC-25 (Phone compact): the chip row scrolls horizontally. */
    @Test
    fun ac25PhoneLayout() = runComposeUiTest { assertLayout(DeviceType.Phone, 360, 640, scrollableChips = true) }

    /** AC-25 (Desktop). */
    @Test
    fun ac25DesktopLayout() = runComposeUiTest { assertLayout(DeviceType.Desktop, 1280, 800, scrollableChips = false) }

    /** AC-25: per-section empty state, inline loading, and error with Retry. */
    @Test
    fun ac25EmptyLoadingAndErrorStates() = runComposeUiTest {
        val auth = signedIn()
        val gate = CompletableDeferred<Unit>()
        val youtube = ScriptedYouTube(auth).apply {
            feeds["WL:null"] = AppResult.Success(tv.telvy.data.youtube.api.Page(emptyList(), null))
            feeds["LL:null"] = AppResult.Failure(AppError.Network("offline"))
            gates["history:null"] = gate
        }
        library(auth, youtube, DeviceType.Desktop, 1280, 800)
        chip(LibrarySection.WatchLater).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { exists(LibraryTags.EMPTY) }
        onNode(hasText("Your Watch later list is empty.")).assertExists()

        chip(LibrarySection.Liked).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { onAllNodes(hasText("Retry")).fetchSemanticsNodes().isNotEmpty() }
        onNode(hasText("No connection. Check your network and try again.")).assertExists()
        youtube.feeds.remove("LL:null")
        onNode(hasText("Retry")).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { exists(LibraryTags.videoCard(videoId(1, "aL"))) }

        chip(LibrarySection.History).performSemanticsAction(SemanticsActions.OnClick)
        // cards-and-rows-restyle AC-15: grid loading is a skeleton (progress node), not a "Loading…" text.
        waitUntil { onAllNodes(hasContentDescription("Loading…")).fetchSemanticsNodes().isNotEmpty() }
        gate.complete(Unit)
        waitUntil { exists(LibraryTags.videoCard(videoId(1, "ah"))) }
    }

    /** AC-16a (UI): while the account state loads, only the loading indicator is shown. */
    @Test
    fun ac16aLoadingShowsOnlyTheIndicator() = runComposeUiTest {
        val auth = TestAuthRepository(loadState = AuthLoadState.Loading)
        library(auth, ScriptedYouTube(auth))
        onNodeWithTag(LibraryTags.LOADING).assertExists()
        onNodeWithTag(LibraryTags.CHIPS).assertDoesNotExist()
        onNodeWithTag(LibraryTags.HEADER_SIGN_IN).assertDoesNotExist()
        auth.finishLoading(accounts = listOf(accountA), active = accountA)
        waitUntil { exists(LibraryTags.CHIPS) }
        onNode(hasText(accountA.displayName)).assertExists()
    }
}
