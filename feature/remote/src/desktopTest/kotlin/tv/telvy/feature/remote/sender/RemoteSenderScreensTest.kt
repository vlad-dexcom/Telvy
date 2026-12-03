@file:OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)

package tv.telvy.feature.remote.sender

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.testing.FakeClock
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.DiscoveredScreen
import tv.telvy.data.remote.api.sender.DiscoveryState
import tv.telvy.data.remote.api.sender.LostReason
import tv.telvy.data.remote.api.sender.SavedScreen
import tv.telvy.data.remote.api.sender.SavedScreenId
import tv.telvy.data.remote.api.sender.ScreenKind
import tv.telvy.data.remote.api.sender.SenderCommand
import tv.telvy.data.remote.api.sender.SenderError
import tv.telvy.data.remote.api.sender.SenderQueue
import tv.telvy.data.remote.api.sender.SenderResult
import tv.telvy.data.remote.api.sender.SenderState
import tv.telvy.data.remote.api.sender.TakeBackResult
import tv.telvy.data.remote.api.sender.TvPlayState
import tv.telvy.data.remote.testing.FakeRemoteSender
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.feature.remote.Device
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * remote-sender PR-S2 phone UI with [FakeRemoteSender]: AC-S31–AC-S35 (Connect and remote screens), AC-S45
 * (accessibility), AC-S50/AC-S52 (Watch on phone sheet and the mini-controller entry).
 */
@Suppress("TooManyFunctions")
class RemoteSenderScreensTest {
    /** Paused: while Playing the progress ticks every 500 ms, so only the tests with a manual clock use Playing. */
    private fun paused(
        approval: ApprovalState = ApprovalState.Active,
        online: Boolean = true,
        queue: SenderQueue? = null,
        hasPrevious: Boolean = false,
        hasNext: Boolean = false,
    ) = connected(
        approval,
        online,
        playback(state = TvPlayState.Paused, hasPrevious = hasPrevious, hasNext = hasNext),
        queue,
    )

    private val previousLocale = Locale.getDefault()
    private val sender = FakeRemoteSender()
    private val source = FakeYouTubeSource()
    private val clock = FakeClock(Instant.fromEpochMilliseconds(0))
    private val events = mutableListOf<String>()

    @BeforeTest
    fun setUp() {
        Locale.setDefault(Locale.ENGLISH)
        Dispatchers.setMain(UnconfinedTestDispatcher())
        source.videoDetailsResult = AppResult.Success(details(VideoA, "Title A"))
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        Locale.setDefault(previousLocale)
    }

    private fun ComposeUiTest.phone(content: @Composable () -> Unit) {
        setContent {
            Box(Modifier.requiredSize(400.dp, 760.dp)) {
                Device(DeviceType.Phone) { Box(Modifier.fillMaxSize()) { content() } }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.connect(): SenderConnectViewModel {
        val vm = SenderConnectViewModel(sender, "Telvy (Android)")
        phone {
            RemoteSenderConnectScreen(vm, onConnected = { events += "connected" }, onBack = { events += "back" })
        }
        return vm
    }

    private fun ComposeUiTest.control(): SenderControlViewModel {
        val vm = SenderControlViewModel(sender, source, clock)
        phone {
            Box(Modifier.fillMaxSize()) {
                RemoteSenderControlScreen(vm, onBack = { events += "back" }, onConnectOther = { events += "other" })
                RemoteSenderOverlays(
                    vm,
                    onOpenPlayer = { events += "open:${it.videoId.value}:${it.playlistId?.value}:${it.start}" },
                    onConnectOther = { events += "other" },
                )
            }
        }
        return vm
    }

    /** AC-S31: saved TVs (most recent first), discovered TVs, the code field; 12 pasted digits enable Connect. */
    @Test
    fun senderAcS31ConnectScreenListsAndCode() = runComposeUiTest {
        sender.savedScreens.value = listOf(
            SavedScreen(SavedScreenId("s1"), "Bedroom", ScreenKind.Telvy, Instant.fromEpochMilliseconds(2)),
            SavedScreen(SavedScreenId("s2"), "Kitchen", ScreenKind.YouTube, Instant.fromEpochMilliseconds(1)),
        )
        sender.discoveryFlow = kotlinx.coroutines.flow.flow {
            emit(DiscoveryState.Found(listOf(DiscoveredScreen("Living room TV", ScreenKind.Telvy, "h1")), true))
            kotlinx.coroutines.awaitCancellation()
        }
        connect()
        onNodeWithTag(RemoteSenderTags.saved(0)).assertTextContains("Bedroom", substring = true)
        onNodeWithTag(RemoteSenderTags.saved(1)).assertTextContains("Kitchen", substring = true)
        onNodeWithTag(RemoteSenderTags.discovered(0)).assertTextContains("Living room TV", substring = true)
        onNodeWithTag(RemoteSenderTags.SEARCHING).assertExists()
        onNodeWithTag(RemoteSenderTags.CODE_CONNECT).assertIsNotEnabled()
        onNodeWithTag(RemoteSenderTags.CODE_FIELD).performTextInput("123 456 789 012")
        waitForIdle()
        onNodeWithTag(RemoteSenderTags.CODE_CONNECT).assertIsEnabled().performScrollTo().performClick()
        onNodeWithTag(RemoteSenderTags.saved(1)).performScrollTo().performClick()
        onNodeWithTag(RemoteSenderTags.discovered(0)).performScrollTo().performClick()
        waitForIdle()
        assertEquals(listOf("code:123456789012:true", "saved:s2", "connect:h1:true"), sender.calls)
    }

    /** AC-S31: errors for not found, network and the empty Wi-Fi search with "Search again". */
    @Test
    fun senderAcS31Errors() = runComposeUiTest {
        sender.discoveryFlow = kotlinx.coroutines.flow.flowOf(DiscoveryState.Found(emptyList(), searching = false))
        connect()
        onNodeWithTag(RemoteSenderTags.DISCOVERY_MESSAGE).assertTextContains("No TVs found", substring = true)
        onNodeWithTag(RemoteSenderTags.SEARCH_AGAIN).assertExists()
        onNodeWithTag(RemoteSenderTags.CODE_FIELD).performTextInput("123456789012")
        sender.result = SenderResult.Failed(SenderError.CodeNotFound)
        onNodeWithTag(RemoteSenderTags.CODE_CONNECT).performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag(RemoteSenderTags.CODE_ERROR).assertTextContains("wasn't found", substring = true)
        sender.result = SenderResult.Failed(SenderError.Network)
        onNodeWithTag(RemoteSenderTags.CODE_CONNECT).performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag(RemoteSenderTags.CODE_ERROR).assertTextContains("Couldn't reach the TV", substring = true)
    }

    /** AC-S32: "Allow ‹phone› on the TV" with the TV check copy until Active, then onConnected; NoResponse actions. */
    @Test
    fun senderAcS32WaitingThenConnected() = runComposeUiTest {
        connect()
        sender.state.value = paused(ApprovalState.WaitingForTv)
        onNodeWithTag(RemoteSenderTags.CODE_FIELD).performTextInput("123456789012")
        onNodeWithTag(RemoteSenderTags.CODE_CONNECT).performScrollTo().performClick()
        waitForIdle()
        onNodeWithText("Allow Telvy (Android) on the TV").assertExists()
        onNodeWithText("Confirm on the TV", substring = true).assertExists()
        sender.state.value = paused(ApprovalState.NoResponse)
        waitForIdle()
        onNodeWithTag(RemoteSenderTags.NO_RESPONSE).assertExists()
        onNodeWithTag(RemoteSenderTags.TRY_AGAIN).assertExists()
        onNodeWithTag(RemoteSenderTags.CANCEL).assertExists()
        assertTrue(events.isEmpty())
        sender.state.value = paused(ApprovalState.Active)
        waitForIdle()
        assertEquals(listOf("connected"), events)
    }

    /** AC-S33: Remember on by default; disabled with the message when SecureStorage is unavailable. */
    @Test
    fun senderAcS33RememberSwitch() = runComposeUiTest {
        sender.canRemember.value = false
        connect()
        onNodeWithTag(RemoteSenderTags.REMEMBER).assertIsNotEnabled()
        onNodeWithTag(RemoteSenderTags.REMEMBER_UNAVAILABLE).assertExists()
        sender.canRemember.value = true
        waitForIdle()
        onNodeWithTag(RemoteSenderTags.REMEMBER).assertIsEnabled()
        onNodeWithTag(RemoteSenderTags.REMEMBER_UNAVAILABLE).assertDoesNotExist()
        onNodeWithTag(RemoteSenderTags.REMEMBER).performScrollTo().performClick()
        onNodeWithTag(RemoteSenderTags.CODE_FIELD).performTextInput("123456789012")
        onNodeWithTag(RemoteSenderTags.CODE_CONNECT).performScrollTo().performClick()
        waitForIdle()
        assertEquals("code:123456789012:false", sender.calls.last())
    }

    /** AC-S34: controls disabled unless Active and online; each control calls its matching command. */
    @Test
    fun senderAcS34RemoteScreenControls() = runComposeUiTest {
        sender.state.value = paused(ApprovalState.WaitingForTv)
        control()
        val controls = listOf(
            RemoteSenderTags.PLAY_PAUSE,
            RemoteSenderTags.BACK_10,
            RemoteSenderTags.FORWARD_10,
            RemoteSenderTags.SEEK_BAR,
            RemoteSenderTags.VOLUME,
            RemoteSenderTags.MUTE,
            RemoteSenderTags.STOP,
        )
        controls.forEach { onNodeWithTag(it).assertIsNotEnabled() }
        sender.state.value = paused(online = false)
        waitForIdle()
        controls.forEach { onNodeWithTag(it).assertIsNotEnabled() }
        sender.state.value = paused(
            hasPrevious = true,
            hasNext = true,
            queue = SenderQueue(listOf(VideoA, VideoB), 0, null),
        )
        waitForIdle()
        controls.forEach { onNodeWithTag(it).assertIsEnabled() }
        onNodeWithTag(RemoteSenderTags.STATUS).assertTextContains("Connected")
        listOf(
            RemoteSenderTags.PLAY_PAUSE,
            RemoteSenderTags.BACK_10,
            RemoteSenderTags.FORWARD_10,
            RemoteSenderTags.PREVIOUS,
            RemoteSenderTags.NEXT,
            RemoteSenderTags.MUTE,
            RemoteSenderTags.STOP,
            RemoteSenderTags.queueItem(1),
        ).forEach { onNodeWithTag(it).performScrollTo().performClick() }
        onNodeWithTag(
            RemoteSenderTags.SEEK_BAR
        ).performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) {
            it(0.8f)
        }
        onNodeWithTag(RemoteSenderTags.VOLUME).performSemanticsAction(SemanticsActions.SetProgress) { it(0.25f) }
        onNodeWithTag(RemoteSenderTags.DISCONNECT).performScrollTo().performClick()
        waitForIdle()
        assertEquals(
            listOf(
                SenderCommand.Play,
                SenderCommand.SeekBy((-10).seconds),
                SenderCommand.SeekBy(10.seconds),
                SenderCommand.Previous,
                SenderCommand.Next,
                SenderCommand.SetVolume(40, true),
                SenderCommand.Stop,
                SenderCommand.PlayQueue(listOf(VideoA, VideoB), 1, null, Duration.ZERO),
                SenderCommand.SeekTo(80.seconds),
                SenderCommand.SetVolume(25, null),
            ),
            sender.commands,
        )
        assertEquals("disconnect", sender.calls.last())
    }

    /** AC-S34: while Playing the progress bar advances with the injected clock. */
    @Test
    fun senderAcS34ProgressAdvancesWhilePlaying() = runComposeUiTest {
        mainClock.autoAdvance = false
        sender.state.value = connected()
        control()
        mainClock.advanceTimeBy(100)
        assertEquals(0.3f, progress(RemoteSenderTags.SEEK_BAR), 0.01f)
        clock.advanceBy(20.seconds)
        mainClock.advanceTimeBy(600)
        assertEquals(0.5f, progress(RemoteSenderTags.SEEK_BAR), 0.01f)
    }

    /** AC-S34: a paused TV's progress does not move. */
    @Test
    fun senderAcS34PausedProgressStays() = runComposeUiTest {
        sender.state.value = paused()
        control()
        clock.advanceBy(20.seconds)
        mainClock.advanceTimeBy(600)
        assertEquals(0.3f, progress(RemoteSenderTags.SEEK_BAR), 0.01f)
    }

    /** AC-S35: Lost shows both explanations with Link again and Forget. */
    @Test
    fun senderAcS35LostState() = runComposeUiTest {
        sender.state.value = SenderState.Lost(SenderTv, LostReason.ScreenOffline)
        control()
        onNodeWithText("The TV may be off", substring = true).assertExists()
        onNodeWithText("the link was removed on the TV", substring = true).assertExists()
        onNodeWithTag(RemoteSenderTags.LINK_AGAIN).performScrollTo().performClick()
        onNodeWithTag(RemoteSenderTags.FORGET).performScrollTo().performClick()
        waitForIdle()
        assertEquals(listOf("other"), events)
        assertEquals("forget:local1", sender.calls.last())
    }

    /** AC-S45: every control has a content description and a 48 dp target; the status is a polite live region. */
    @Test
    fun senderAcS45Accessibility() = runComposeUiTest {
        sender.state.value = paused(hasPrevious = true, hasNext = true)
        control()
        listOf(
            RemoteSenderTags.PLAY_PAUSE,
            RemoteSenderTags.BACK_10,
            RemoteSenderTags.FORWARD_10,
            RemoteSenderTags.PREVIOUS,
            RemoteSenderTags.NEXT,
            RemoteSenderTags.MUTE,
            RemoteSenderTags.SEEK_BAR,
            RemoteSenderTags.VOLUME,
        ).forEach { tag ->
            val node = onNodeWithTag(tag).fetchSemanticsNode()
            assertTrue(!node.config.getOrNull(SemanticsProperties.ContentDescription).isNullOrEmpty(), tag)
            val bounds = onNodeWithTag(tag).getBoundsInRoot()
            assertTrue(bounds.bottom - bounds.top >= 48.dp, "$tag height")
        }
        onNodeWithTag(RemoteSenderTags.STATUS).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
    }

    /**
     * AC-S50: the sheet shows the looked-up title with Stop on TV (first, default focus), Leave TV paused, Cancel; the
     * choice calls takeBack and opens the result; tvUpdated = false shows the notice.
     */
    @Test
    fun senderAcS50WatchOnPhoneSheet() = runComposeUiTest {
        sender.state.value = paused(queue = SenderQueue(listOf(VideoA), 0, SenderPlaylist))
        control()
        waitUntil { onAllNodesWithTag(RemoteSenderTags.TITLE).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(RemoteSenderTags.WATCH_ON_PHONE).assertIsEnabled().performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag(RemoteSenderTags.TAKE_BACK_SHEET).assertExists()
        onNode(hasText("Title A") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertExists()
        onNodeWithTag(RemoteSenderTags.TAKE_BACK_STOP).assertIsFocused()
        val stop = onNodeWithTag(RemoteSenderTags.TAKE_BACK_STOP).getBoundsInRoot()
        val pause = onNodeWithTag(RemoteSenderTags.TAKE_BACK_PAUSE).getBoundsInRoot()
        assertTrue(stop.top < pause.top, "Stop on TV first")
        onNodeWithTag(RemoteSenderTags.TAKE_BACK_CANCEL).assertExists()
        sender.takeBackResult = TakeBackResult.Open(VideoA, SenderPlaylist, 42.seconds, tvUpdated = false)
        onNodeWithTag(RemoteSenderTags.TAKE_BACK_STOP).performClick()
        waitForIdle()
        assertEquals("takeBack:Stop", sender.calls.last())
        assertEquals(listOf("open:aaaaaaaaaaa:${SenderPlaylist.value}:42s"), events)
        onNodeWithTag(RemoteSenderTags.NOTICE).assertTextContains("Couldn't stop the TV")
    }

    /** AC-S50: Watch on phone is disabled while the TV is not Active. */
    @Test
    fun senderAcS50DisabledWhileWaiting() = runComposeUiTest {
        sender.state.value = paused(ApprovalState.WaitingForTv)
        control()
        onNodeWithTag(RemoteSenderTags.WATCH_ON_PHONE).assertIsNotEnabled()
    }

    /** AC-S52: the mini-controller's overflow offers Watch on phone under the same rules; tap opens the remote. */
    @Test
    fun senderAcS52MiniControllerOverflow() = runComposeUiTest {
        val vm = SenderControlViewModel(sender, source, clock)
        sender.state.value = paused(ApprovalState.WaitingForTv)
        phone {
            Box(Modifier.fillMaxSize()) {
                RemoteSenderMiniController(vm, onOpen = { events += "open" })
                RemoteSenderOverlays(vm, onOpenPlayer = { events += "player" }, onConnectOther = {})
            }
        }
        onNodeWithTag(RemoteSenderTags.MINI_PLAY_PAUSE).assertIsNotEnabled()
        onNodeWithTag(RemoteSenderTags.MINI_MORE).performClick()
        waitForIdle()
        onNodeWithText("Watch on phone").assertDoesNotExist()
        onNodeWithText("Disconnect").assertExists()
        vm.closeMenu()
        sender.state.value = paused()
        waitForIdle()
        onNodeWithTag(RemoteSenderTags.MINI_PLAY_PAUSE).assertIsEnabled()
        onNodeWithTag(RemoteSenderTags.MINI_MORE).performClick()
        waitForIdle()
        onNodeWithText("Watch on phone").performClick()
        waitForIdle()
        onNodeWithTag(RemoteSenderTags.TAKE_BACK_SHEET).assertExists()
        vm.dismissWatchOnPhone()
        waitForIdle()
        onNodeWithTag(RemoteSenderTags.MINI).performClick()
        assertEquals(listOf("open"), events)
    }

    /** AC-S36 (part): nothing while Idle. */
    @Test
    fun senderAcS36MiniControllerHiddenWhileIdle() = runComposeUiTest {
        val vm = SenderControlViewModel(sender, source, clock)
        phone { RemoteSenderMiniController(vm, onOpen = {}) }
        onNodeWithTag(RemoteSenderTags.MINI).assertDoesNotExist()
    }

    private fun ComposeUiTest.progress(tag: String): Float =
        onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
}
