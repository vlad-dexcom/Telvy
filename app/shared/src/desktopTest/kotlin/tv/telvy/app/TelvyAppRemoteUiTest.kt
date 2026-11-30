package tv.telvy.app

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import org.koin.dsl.module
import org.koin.mp.KoinPlatform
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.SettingsRoute
import tv.telvy.core.navigation.VideoRoute
import tv.telvy.data.remote.api.PairingRequest
import tv.telvy.data.remote.api.PairingRequestId
import tv.telvy.data.remote.api.PairingVia
import tv.telvy.data.remote.api.RemoteControl
import tv.telvy.data.remote.api.RemoteDevice
import tv.telvy.data.remote.api.RemoteDeviceId
import tv.telvy.data.remote.api.RemoteDeviceKind
import tv.telvy.data.remote.testing.FakeRemoteControl
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** remote-control AC-48 (route lifecycle), AC-51 (prompt above the player) and AC-54 (section per platform). */
@OptIn(ExperimentalTestApi::class)
class TelvyAppRemoteUiTest : TelvyAppUiTest() {
    private val previous = Locale.getDefault()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restoreLocale() = Locale.setDefault(previous)

    private val remoteSection = "settings_section_RemoteControl"

    @Test
    fun remoteControlAc54NoSectionWithoutTheRemoteModule() = runComposeUiTest {
        start()
        app(DeviceType.Desktop, 1024.dp, 768.dp)
        runOnIdle { nav.navigate(SettingsRoute) }
        waitForIdle()
        onNodeWithTag("settings_two_panes").assertExists()
        onNodeWithTag(remoteSection).assertDoesNotExist()
    }

    @Test
    fun remoteControlAc54SectionOnReceiversOffByDefault() = runComposeUiTest {
        start(remoteModule)
        assertNotNull(KoinPlatform.getKoin().getOrNull<RemoteReceiver>())
        app(DeviceType.Desktop, 1024.dp, 768.dp)
        runOnIdle { nav.navigate(SettingsRoute) }
        waitForIdle()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(remoteSection).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(remoteSection).performClick()
        waitForIdle()
        onNodeWithTag("remote_settings_toggle").assertExists()
        onNodeWithTag("remote_settings_link_code").assertDoesNotExist()
    }

    /** AC-48: the player is registered while its route is the visible entry; AC-51: the prompt is above it. */
    @Test
    fun remoteControlAc48Ac51PlayerRegistrationAndPromptAboveThePlayer() = runComposeUiTest {
        val fake = FakeRemoteControl()
        start(remoteModule, module { single<RemoteControl> { fake } })
        mainClock.autoAdvance = false
        app(DeviceType.Tv, 960.dp, 540.dp)
        val hub = KoinPlatform.getKoin().get<AppRemotePlaybackHub>()
        runOnIdle { nav.navigate(PlayerRoute("aaaaaaaaaaa")) }
        mainClock.advanceTimeBy(500)
        waitForIdle()
        assertNotNull(hub.target.value)
        runOnIdle { nav.navigate(VideoRoute("aaaaaaaaaaa")) }
        mainClock.advanceTimeBy(500)
        waitForIdle()
        assertNull(hub.target.value)
        runOnIdle { nav.popBackStack() }
        mainClock.advanceTimeBy(500)
        waitForIdle()
        assertNotNull(hub.target.value)
        // A pairing request: the prompt takes focus above the player; Back dismisses it and stays on the player.
        val device = RemoteDevice(RemoteDeviceId("p1"), "Pixel", RemoteDeviceKind.Phone)
        fake.pairingRequests.value = listOf(PairingRequest(PairingRequestId("r1"), device, PairingVia.LinkCode, false))
        mainClock.advanceTimeBy(100)
        waitForIdle()
        mainClock.advanceTimeBy(100)
        waitForIdle()
        onNodeWithTag("remote_prompt_deny").assertIsFocused()
        mainClock.advanceTimeBy(1_500)
        waitForIdle()
        press(Key.Back)
        assertEquals(listOf("dismiss:r1"), fake.calls)
        assertTrue(runOnIdle { nav.currentDestination?.hasRoute<PlayerRoute>() == true })
    }
}
