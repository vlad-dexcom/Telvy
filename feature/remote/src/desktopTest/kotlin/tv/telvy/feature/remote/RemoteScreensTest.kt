@file:OptIn(ExperimentalTestApi::class)

package tv.telvy.feature.remote

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.darkTelvyColors
import tv.telvy.data.remote.api.DiscoveryStatus
import tv.telvy.data.remote.api.LinkCodeState
import tv.telvy.data.remote.api.LoungeStatus
import tv.telvy.data.remote.api.RemoteControlState
import tv.telvy.data.remote.api.RemoteDeviceId
import tv.telvy.data.remote.api.RemoteError
import tv.telvy.data.remote.testing.FakeRemoteControl
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

/** remote-control AC-52 (notice), AC-53 (link code), AC-54 and AC-69 (settings section content). */
class RemoteScreensTest {
    private var previousLocale: Locale = Locale.getDefault()

    @BeforeTest
    fun english() {
        previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.ENGLISH)
    }

    @AfterTest
    fun restore() {
        Locale.setDefault(previousLocale)
    }

    private fun running(
        connected: List<tv.telvy.data.remote.api.RemoteDevice> = emptyList(),
        approved: List<tv.telvy.data.remote.api.RemoteDevice> = emptyList(),
        tainted: Boolean = false,
        discovery: DiscoveryStatus = DiscoveryStatus.Advertising,
    ) = RemoteControlState.Running(LoungeStatus.Connected, discovery, connected, approved, false, tainted)

    /** AC-52: approved devices get "connected"/"disconnected" for 5 s, never focus; unapproved ones get none. */
    @Test
    fun remoteControlAc52NoticeForApprovedDevicesOnlyWithoutFocus() = runComposeUiTest {
        mainClock.autoAdvance = false
        val remote = FakeRemoteControl()
        val phone = device("p1", "Pixel")
        val stranger = device("s1", "Stranger")
        remote.state.value = running(approved = listOf(phone))
        setContent {
            Device {
                Column {
                    val first = remember { FocusRequester() }
                    Box(Modifier.testTag("content").initialFocus(first).focusable())
                    RemoteConnectionNotice(remote)
                }
            }
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        remote.state.value = running(connected = listOf(phone), approved = listOf(phone))
        mainClock.advanceTimeByFrame()
        waitForIdle()
        onNodeWithTag(RemoteTags.NOTICE).assertTextEquals("Pixel connected")
        onNodeWithTag("content").assertIsFocused()
        press(Key.DirectionDown)
        onNodeWithTag("content").assertIsFocused()
        mainClock.advanceTimeBy(NoticeDuration.inWholeMilliseconds + 100)
        waitForIdle()
        assertEquals(0, count(RemoteTags.NOTICE))
        // An unapproved (prompted) device produces no notice.
        remote.state.value = running(connected = listOf(phone, stranger), approved = listOf(phone))
        remote.pairingRequests.value = listOf(request("s1", "Stranger"))
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertEquals(0, count(RemoteTags.NOTICE))
        remote.state.value = running(connected = listOf(stranger), approved = listOf(phone))
        mainClock.advanceTimeByFrame()
        waitForIdle()
        onNodeWithTag(RemoteTags.NOTICE).assertTextEquals("Pixel disconnected")
        mainClock.advanceTimeBy(NoticeDuration.inWholeMilliseconds + 100)
        waitForIdle()
        // T5: a device claiming the approved ID is prompted and dismissed: it stays connected, never "connected".
        remote.state.value = running(connected = listOf(stranger, phone), approved = listOf(phone))
        remote.pairingRequests.value = listOf(request("p1", "Pixel", claims = true))
        mainClock.advanceTimeByFrame()
        waitForIdle()
        remote.pairingRequests.value = emptyList()
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertEquals(0, count(RemoteTags.NOTICE))
    }

    /** AC-53: grouped code, refresh on change, error with retry, collection stops when left. */
    @Test
    fun remoteControlAc53LinkCodeScreen() = runComposeUiTest {
        val remote = FakeRemoteControl()
        val codes = MutableStateFlow<LinkCodeState>(LinkCodeState.Loading)
        var collectors = 0
        var active = 0
        remote.linkCodeFlow = flow {
            collectors++
            active++
            try {
                codes.collect { emit(it) }
            } finally {
                active--
            }
        }
        var shown by mutableStateOf(true)
        var backs = 0
        setContent { Device { if (shown) RemoteLinkCodeScreen(remote, onBack = { backs++ }) } }
        waitForIdle()
        assertEquals(1, count(RemoteTags.LINK_LOADING))
        codes.value = LinkCodeState.Code("123456789012", Instant.fromEpochSeconds(0))
        waitForIdle()
        onNodeWithTag(RemoteTags.LINK_CODE).assertTextEquals("123 456 789 012")
        codes.value = LinkCodeState.Code("000111222333", Instant.fromEpochSeconds(240))
        waitForIdle()
        onNodeWithTag(RemoteTags.LINK_CODE).assertTextEquals("000 111 222 333")
        codes.value = LinkCodeState.Failed(RemoteError.Network)
        waitForIdle()
        assertEquals(1, count(RemoteTags.LINK_ERROR))
        onNodeWithTag(RemoteTags.LINK_RETRY).performClick()
        waitForIdle()
        assertEquals(2, collectors)
        codes.value = LinkCodeState.Code("999888777666", Instant.fromEpochSeconds(0))
        waitForIdle()
        onNodeWithTag(RemoteTags.LINK_CODE).assertTextEquals("999 888 777 666")
        onNodeWithTag(RemoteTags.LINK_BACK).performClick()
        assertEquals(1, backs)
        assertEquals(1, active)
        shown = false
        waitForIdle()
        assertEquals(0, active)
    }

    private class RecordingActions : RemoteSettingsActions {
        val calls = mutableListOf<String>()

        override fun setEnabled(enabled: Boolean) {
            calls += "enabled:$enabled"
        }

        override fun setDiscoveryEnabled(enabled: Boolean) {
            calls += "discovery:$enabled"
        }

        override fun openLinkCode() {
            calls += "link"
        }

        override fun forget(id: RemoteDeviceId) {
            calls += "forget:${id.value}"
        }

        override fun resetPairing() {
            calls += "reset"
        }
    }

    private fun uiState(
        enabled: Boolean = true,
        storageUnavailable: Boolean = false,
        discoverySupported: Boolean = true,
        control: RemoteControlState = running(),
    ) = RemoteSettingsUiState(enabled, storageUnavailable, true, discoverySupported, control, emptySet())

    /** AC-54 (content): toggle, Forget, Reset pairing (the app asks the confirmation), tainted warning. */
    @Test
    fun remoteControlAc54SettingsContentRows() = runComposeUiTest {
        val actions = RecordingActions()
        val phone = device("p1", "Pixel")
        var state by mutableStateOf(uiState(enabled = false))
        setContent { Device { RemoteControlSettingsContent(state, actions) } }
        waitForIdle()
        assertEquals(0, count(RemoteTags.SETTINGS_LINK_CODE))
        onNodeWithTag(RemoteTags.SETTINGS_TOGGLE).performClick()
        state = uiState(control = running(connected = listOf(phone), approved = listOf(phone), tainted = true))
        waitForIdle()
        onNodeWithText("Status: Connected · Visible on your network").assertExists()
        assertEquals(1, count(RemoteTags.TAINTED))
        assertEquals(1, count(RemoteTags.connected("p1")))
        onNodeWithTag(RemoteTags.forget("p1")).performClick()
        onNodeWithTag(RemoteTags.SETTINGS_LINK_CODE).performClick()
        onNodeWithTag(RemoteTags.SETTINGS_RESET).performClick()
        onNodeWithTag(RemoteTags.SETTINGS_DISCOVERY).performClick()
        assertEquals(listOf("enabled:true", "forget:p1", "link", "reset", "discovery:false"), actions.calls)
    }

    /** screens-restyle AC-55: remote settings rows are §3.2 rows; the tainted warning is a TelvyNotice(Warning). */
    @Test
    fun screensRestyleAc55RowsAndWarning() = runComposeUiTest {
        val phone = device("p1", "Pixel")
        val state = uiState(control = running(connected = listOf(phone), approved = listOf(phone), tainted = true))
        setContent { Device { RemoteControlSettingsContent(state, RecordingActions()) } }
        waitForIdle()
        fun role(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)
        onNodeWithTag(RemoteTags.SETTINGS_TOGGLE).assert(role(Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On"))
        onNodeWithTag(RemoteTags.SETTINGS_DISCOVERY).assert(role(Role.Switch))
        listOf(RemoteTags.SETTINGS_LINK_CODE, RemoteTags.forget("p1"), RemoteTags.SETTINGS_RESET).forEach {
            onNodeWithTag(it).assert(role(Role.Button))
        }
        val colors = darkTelvyColors()
        fun count(tag: String, color: Color): Int {
            val map = onNodeWithTag(tag).captureToImage().toPixelMap()
            return (0 until map.height).sumOf { y -> (0 until map.width).count { x -> map[x, y] == color } }
        }
        // Warning notice: `error` icon and text on its own `surfaceVariant` (Level2) surface.
        assertTrue(count(RemoteTags.TAINTED, colors.error) > 0)
        assertTrue(count(RemoteTags.TAINTED, colors.surfaceVariant) > 0)
        // Forget and Reset pairing are destructive (error label); Link with TV code is not.
        assertTrue(count(RemoteTags.forget("p1"), colors.error) > 0)
        assertTrue(count(RemoteTags.SETTINGS_RESET, colors.error) > 0)
        assertEquals(0, count(RemoteTags.SETTINGS_LINK_CODE, colors.error))
    }

    /** AC-54: with SecureStorage unavailable the toggle is disabled with the message. */
    @Test
    fun remoteControlAc54StorageUnavailableDisablesToggle() = runComposeUiTest {
        val actions = RecordingActions()
        setContent { Device { RemoteControlSettingsContent(uiState(false, storageUnavailable = true), actions) } }
        waitForIdle()
        onNodeWithTag(RemoteTags.SETTINGS_TOGGLE).assertIsNotEnabled()
        onNodeWithText("Secure storage is unavailable on this device").assertExists()
        onNodeWithTag(RemoteTags.SETTINGS_TOGGLE).performClick()
        assertFalse("enabled:true" in actions.calls)
    }

    /** AC-69 (UI): on Windows the discovery switch is hidden; Link with TV code stays. */
    @Test
    fun remoteControlAc69DiscoverySwitchHiddenOnWindows() = runComposeUiTest {
        val control = running(discovery = DiscoveryStatus.UnsupportedPlatform)
        setContent {
            Device {
                RemoteControlSettingsContent(
                    uiState(discoverySupported = false, control = control),
                    RecordingActions()
                )
            }
        }
        waitForIdle()
        assertEquals(0, count(RemoteTags.SETTINGS_DISCOVERY))
        assertEquals(1, count(RemoteTags.SETTINGS_LINK_CODE))
        onNodeWithText("Status: Connected").assertExists()
    }
}
