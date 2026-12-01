package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.dsl.module
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.UpdateRoute
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.remote.api.DiscoveryStatus
import tv.telvy.data.remote.api.LoungeStatus
import tv.telvy.data.remote.api.PairingRequest
import tv.telvy.data.remote.api.PairingRequestId
import tv.telvy.data.remote.api.PairingVia
import tv.telvy.data.remote.api.RemoteControl
import tv.telvy.data.remote.api.RemoteControlState
import tv.telvy.data.remote.api.RemoteDevice
import tv.telvy.data.remote.api.RemoteDeviceId
import tv.telvy.data.remote.api.RemoteDeviceKind
import tv.telvy.data.remote.testing.FakeRemoteControl
import tv.telvy.data.updater.AppVersion
import tv.telvy.data.updater.ReleaseInfo
import tv.telvy.data.updater.UpdateService
import tv.telvy.data.updater.UpdateState
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.VideoDetails
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.feature.player.PlaybackDefaults
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.player.api.FrameRateController
import tv.telvy.player.api.NoOpFrameRateController
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.ui.ScaleMode
import tv.telvy.player.api.ui.VideoSurfaceRenderer
import tv.telvy.player.testing.FakePlayerController
import tv.telvy.player.testing.PlayerFixtures
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * screens-restyle AC-51 (a–c) and AC-53: the pairing prompt on TelvyDialog keeps the three PR-R2 input guarantees
 * above the player, and stays above the update banner and the connection notice (`TelvyApp` with fakes, TV).
 */
@OptIn(ExperimentalTestApi::class)
class TelvyAppPairingPromptUiTest : TelvyAppUiTest() {
    private val previous = Locale.getDefault()
    private val fake = FakeRemoteControl()
    private val controllers = mutableListOf<FakePlayerController>()
    private val video = Fixtures.video.copy(id = PlayerFixtures.videoId, title = "Clip", thumbnails = emptyList())
    private val source = FakeYouTubeSource().apply {
        videoDetailsResult = AppResult.Success(
            VideoDetails(video, "", null, null, emptyList(), null, emptyList(), isUpcoming = false),
        )
        streamsResult = AppResult.Success(PlayerFixtures.streamInfo())
        relatedResult = AppResult.Success(emptyList<ContentItem>())
    }
    private val engine = object : PlayerEngine {
        override fun createController(): PlayerController = FakePlayerController().also { controllers += it }

        override val surfaceRenderer: VideoSurfaceRenderer = object : VideoSurfaceRenderer {
            @androidx.compose.runtime.Composable
            override fun VideoSurface(controller: PlayerController, modifier: Modifier, scaleMode: ScaleMode) {
                Box(modifier)
            }
        }
        override val frameRateController: FrameRateController = NoOpFrameRateController
        override val defaults: PlaybackDefaults = PlaybackDefaults(allowSoftwareDecoding = true, preferHdr = false)
    }
    private val device = RemoteDevice(RemoteDeviceId("p1"), "Pixel", RemoteDeviceKind.Phone)

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restoreLocale() = Locale.setDefault(previous)

    private fun ComposeUiTest.frames(n: Int = 3) = repeat(n) {
        mainClock.advanceTimeByFrame()
        waitForIdle()
    }

    private fun ComposeUiTest.prompt(id: String = "r1") {
        fake.pairingRequests.value = listOf(PairingRequest(PairingRequestId(id), device, PairingVia.LinkCode, false))
        frames()
    }

    private fun ComposeUiTest.promptShown() = onAllNodesWithTag(PROMPT).fetchSemanticsNodes().isNotEmpty()

    /**
     * AC-51 (a) Back at +0.5 s does not dismiss and the prompt stays; Back at +1.1 s dismisses once. (b) The player
     * overlay requesting focus leaves focus on Deny within one frame. (c) MediaPlayPause, MediaNext, a letter and
     * Key.Search send no command to the player, open no voice search and leave the prompt open.
     */
    @Test
    fun ac51PromptKeepsTheInputGuaranteesAboveThePlayer() = runComposeUiTest {
        start(
            remoteModule,
            module {
                single<RemoteControl> { fake }
                single<YouTubeSource> { source }
                single<PlayerEngine> { engine }
            }
        )
        mainClock.autoAdvance = false
        app(DeviceType.Tv, 960.dp, 540.dp)
        runOnIdle { nav.navigate(PlayerRoute(PlayerFixtures.videoId.value)) }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        val player = controllers.single()
        runOnIdle { player.becomeReady() }
        frames()
        assertTrue(onAllNodesWithTag(PLAY_PAUSE).fetchSemanticsNodes().isNotEmpty(), "player overlay shown")
        prompt()
        onNodeWithTag(DENY).assertIsFocused()

        // (c) No key reaches the player or the root voice handler; the prompt stays.
        val commands = player.commands
        listOf(Key.MediaPlayPause, Key.MediaNext, Key.A, Key.Search).forEach { press(it) }
        frames()
        assertEquals(commands, player.commands, "no player command")
        assertTrue(runOnIdle { nav.currentDestination?.hasRoute<PlayerRoute>() == true }, "no voice search")
        assertTrue(promptShown())
        onNodeWithTag(DENY).assertIsFocused()

        // (b) The overlay takes focus (e.g. it reappears): it is back on Deny within one frame.
        onNodeWithTag(PLAY_PAUSE).performSemanticsAction(SemanticsActions.RequestFocus)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        onNodeWithTag(DENY).assertIsFocused()
        onNodeWithTag(PLAY_PAUSE).assertIsNotFocused()
        assertEquals(commands, player.commands)

        // (a) Back inside the guard does nothing; after it, Back dismisses once and the player stays.
        fake.pairingRequests.value = emptyList()
        frames()
        prompt("r2")
        mainClock.advanceTimeBy(500)
        waitForIdle()
        press(Key.Back)
        frames()
        assertEquals(emptyList(), fake.calls)
        assertTrue(promptShown())
        mainClock.advanceTimeBy(600)
        waitForIdle()
        press(Key.Back)
        assertEquals(listOf("dismiss:r2"), fake.calls)
        assertTrue(runOnIdle { nav.currentDestination?.hasRoute<PlayerRoute>() == true })
        assertEquals(commands, player.commands)
    }

    /**
     * AC-53: with the update banner and a connection notice visible, the prompt is on top: a click at the centre of
     * the banner's Details button does nothing, and D-pad focus cannot reach the banner's buttons.
     */
    @Test
    fun ac53PromptIsAboveTheBannerAndTheNotice() = runComposeUiTest {
        val updates = object : UpdateService {
            override val state = MutableStateFlow<UpdateState>(
                UpdateState.Available(ReleaseInfo(AppVersion(2, 0, 0), "", 1), fromAutoCheck = true),
            )

            override suspend fun check(userInitiated: Boolean) = Unit

            override suspend fun download() = Unit

            override suspend fun install() = Unit

            override fun cancel() = Unit

            override suspend fun skip(version: AppVersion) = Unit

            override fun openInstallPermissionSettings(): Boolean = false
        }
        fake.state.value = running(connected = emptyList())
        start(
            remoteModule,
            module {
                single<RemoteControl> { fake }
                single<UpdateService> { updates }
            }
        )
        mainClock.autoAdvance = false
        app(DeviceType.Tv, 960.dp, 540.dp)
        frames()
        fake.state.value = running(connected = listOf(device))
        frames()
        onNodeWithTag(NOTICE).assertExists()
        onNodeWithTag(BANNER_DETAILS).assertExists()
        prompt()
        onNodeWithTag(DENY).assertIsFocused()
        onNodeWithTag(NOTICE).assertExists()

        val details = onNodeWithTag(BANNER_DETAILS).getBoundsInRoot()
        onRoot().performTouchInput {
            click(
                androidx.compose.ui.geometry.Offset(
                    ((details.left + details.right) / 2).toPx(),
                    ((details.top + details.bottom) / 2).toPx(),
                )
            )
        }
        frames()
        assertTrue(runOnIdle { nav.currentDestination?.hasRoute<UpdateRoute>() != true }, "the banner did not act")
        assertTrue(promptShown())
        listOf(Key.DirectionUp, Key.DirectionUp, Key.DirectionLeft, Key.DirectionRight, Key.DirectionDown).forEach {
            press(it)
            onNodeWithTag(BANNER_DETAILS).assertIsNotFocused()
            onNodeWithTag(BANNER_LATER).assertIsNotFocused()
        }
        assertEquals(emptyList(), fake.calls)
    }

    private fun running(connected: List<RemoteDevice>) = RemoteControlState.Running(
        LoungeStatus.Connected,
        DiscoveryStatus.Advertising,
        connected,
        listOf(device),
        false,
        false,
    )

    private companion object {
        const val PROMPT = "remote_prompt"
        const val DENY = "remote_prompt_deny"
        const val NOTICE = "remote_notice"
        const val PLAY_PAUSE = "player_play_pause"
        const val BANNER_DETAILS = "update_banner_details"
        const val BANNER_LATER = "update_banner_later"
    }
}
