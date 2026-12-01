package tv.telvy.app

import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.SearchRoute
import tv.telvy.core.navigation.SettingsRoute
import tv.telvy.core.ui.component.ItemMenu
import tv.telvy.core.ui.component.ItemMenuAction
import tv.telvy.core.ui.component.ScreenBackHandler
import tv.telvy.core.ui.component.TelvyDialog
import tv.telvy.core.ui.component.TelvySheet
import tv.telvy.data.remote.api.PairingRequest
import tv.telvy.data.remote.api.PairingRequestId
import tv.telvy.data.remote.api.PairingVia
import tv.telvy.data.remote.api.RemoteDevice
import tv.telvy.data.remote.api.RemoteDeviceId
import tv.telvy.data.remote.api.RemoteDeviceKind
import tv.telvy.data.remote.testing.FakeRemoteControl
import tv.telvy.data.updater.UpdateService
import tv.telvy.feature.remote.RemotePairingPrompt
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * screens-restyle §3.1 platform Back (AC-3, AC-51(a)) and remote-control §3.8: on Android 16+ with targetSdk 36+ the
 * TV remote's Back never arrives as a key event, only through `OnBackPressedDispatcher`. Drives Back exactly that way
 * through `TelvyAppContent` (NavHost + modals) and checks that a shown modal, never the NavHost, receives it, and
 * that a screen's own Back step (`ScreenBackHandler`) runs below the modals and above the NavHost.
 */
@RunWith(RobolectricTestRunner::class)
@Suppress("TooManyFunctions") // One test per scenario plus small Robolectric helpers.
class ModalBackDispatcherTest {
    private val remote = FakeRemoteControl()
    private lateinit var activity: ComponentActivity
    private lateinit var nav: NavHostController
    private var dialog by mutableStateOf(false)
    private var sheet by mutableStateOf(false)
    private var dialogDismissals by mutableIntStateOf(0)
    private var sheetDismissals by mutableIntStateOf(0)
    private var menu by mutableStateOf(false)
    private var menuDismissals by mutableIntStateOf(0)
    private var busyMenu by mutableStateOf(false)
    private var busyMenuDismissals by mutableIntStateOf(0)
    private var screenStep by mutableStateOf(false)
    private var screenSteps by mutableIntStateOf(0)

    @Before
    fun start() {
        startKoin {
            modules(updateUiModule, module { single<UpdateService> { UpdateService.Disabled } })
        }
        // Window focus, so key events reach Compose (the Android 16 double-delivery scenarios below).
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().windowFocusChanged(true).get()
        activity.setContent {
            nav = rememberNavController()
            TelvyAppContent(
                Modifier,
                DeviceType.Tv,
                nav,
                overlay = { RemotePairingPrompt(remote) },
            ) {
                composable<HomeRoute> { BasicText("home") }
                composable<SettingsRoute> { SettingsLike() }
                composable<SearchRoute> { PlayerLike() }
            }
        }
        idle()
        nav.navigate(SettingsRoute)
        idle()
        assertOnSettings()
    }

    @After
    fun stop() = stopKoin()

    /** A Settings-style confirmation (TelvyDialog) and choice list (TelvySheet), as `:feature:settings` builds them. */
    @androidx.compose.runtime.Composable
    private fun SettingsLike() {
        Box(Modifier.fillMaxSize()) {
            BasicText("settings")
            if (dialog) {
                val cancel = remember { FocusRequester() }
                TelvyDialog("Reset settings?", cancel, onDismissRequest = {
                    dialogDismissals++
                    dialog = false
                }) {
                    TelvyButton(onClick = {}, modifier = Modifier.focusRequester(cancel)) { TelvyText("Cancel") }
                }
            }
            if (menu) {
                ItemMenu("Video", listOf(ItemMenuAction("Remove from watch history") {}), onDismissRequest = {
                    menuDismissals++
                    menu = false
                })
            }
            if (busyMenu) {
                ItemMenu(
                    "Video",
                    listOf(ItemMenuAction("Opening channel…", busy = true, keepsMenuOpen = true) {}),
                    onDismissRequest = {
                        busyMenuDismissals++
                        busyMenu = false
                    },
                    notice = "Couldn't open the channel.",
                )
            }
            if (sheet) {
                val first = remember { FocusRequester() }
                TelvySheet("Quality", first, onDismissRequest = {
                    sheetDismissals++
                    sheet = false
                }) {
                    TelvyButton(onClick = {}, modifier = Modifier.focusRequester(first)) { TelvyText("Auto") }
                }
            }
        }
    }

    /** A screen with its own Back step (like the player closing its menu), registered as `:feature:*` screens do. */
    @androidx.compose.runtime.Composable
    private fun PlayerLike() {
        BasicText("player")
        ScreenBackHandler(enabled = screenStep) {
            screenSteps++
            screenStep = false
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /**
     * The 1 s guards are `delay`s in `LaunchedEffect`s; on Android, Compose's UI dispatcher has no own `Delay`, so they
     * run on kotlinx's default (real-time) delay: let real time pass, then run what became due on the main looper.
     */
    private fun pass(millis: Long) {
        Thread.sleep(millis)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        idle()
    }

    private fun back() {
        activity.onBackPressedDispatcher.onBackPressed()
        idle()
    }

    private fun assertOnSettings() =
        assertTrue(nav.currentDestination?.hasRoute<SettingsRoute>() == true, "still on Settings, nothing popped")

    private fun prompt(id: String) {
        val device = RemoteDevice(RemoteDeviceId("p1"), "Pixel", RemoteDeviceKind.Phone)
        remote.pairingRequests.value = listOf(PairingRequest(PairingRequestId(id), device, PairingVia.LinkCode, false))
        idle()
    }

    /** AC-51(a) through the dispatcher: Back before the 1 s guard does nothing; after it, Back dismisses once. */
    @Test
    fun pairingPromptIgnoresAnEarlyDispatcherBackAndDismissesAfterTheGuard() {
        prompt("r1")
        back()
        assertEquals(emptyList(), remote.calls, "early Back does nothing")
        assertOnSettings()
        pass(GUARD_PASSED)
        back()
        assertEquals(listOf("dismiss:r1"), remote.calls)
        assertOnSettings()
    }

    /** The prompt stays on top of a Settings dialog: Back goes to the prompt, not to the dialog or the NavHost. */
    @Test
    fun dispatcherBackGoesToThePromptAboveADialog() {
        dialog = true
        idle()
        prompt("r2")
        pass(GUARD_PASSED)
        back()
        assertEquals(listOf("dismiss:r2"), remote.calls)
        assertEquals(0, dialogDismissals, "the dialog below is not dismissed")
        assertTrue(dialog)
        assertOnSettings()
    }

    /** A Settings TelvyDialog and TelvySheet close on a dispatcher Back; the NavHost pops only once none is shown. */
    @Test
    fun settingsDialogAndSheetCloseOnDispatcherBack() {
        dialog = true
        idle()
        back()
        assertEquals(1, dialogDismissals)
        assertFalse(dialog)
        assertOnSettings()

        sheet = true
        idle()
        back()
        assertEquals(1, sheetDismissals)
        assertFalse(sheet)
        assertOnSettings()

        // Nothing shown: Back reaches the NavHost again.
        back()
        assertTrue(nav.currentDestination?.hasRoute<HomeRoute>() == true, "Back pops once no modal is shown")
    }

    /**
     * Back as an Android 16+ device (API 36 TV emulator) delivers it with focus in the app: the Back KeyDown reaches
     * the focused view, then the platform back callback runs, then the KeyUp reaches the focused view as well.
     */
    private fun android16Back() {
        // Frames: FallbackFocus gives the app root focus after the destination's own first frames.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAMES_MS))
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)), "app has focus")
        activity.onBackPressedDispatcher.onBackPressed()
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAMES_MS))
    }

    /** A press delivered as keys and through the dispatcher pops one screen, not two (BackPressTracker). */
    @Test
    fun aBackDeliveredAsKeysAndThroughTheDispatcherPopsOnce() {
        nav.navigate(SearchRoute)
        idle()
        android16Back()
        assertOnSettings()
    }

    /** The same press runs a screen step once and does not pop as well. */
    @Test
    fun aBackDeliveredAsKeysAndThroughTheDispatcherRunsTheScreenStepOnce() {
        nav.navigate(SearchRoute)
        idle()
        screenStep = true
        android16Back()
        assertEquals(1, screenSteps)
        assertOnPlayerLike()
    }

    /**
     * continue-watching AC-28: Home's item menu is a modal layer; an Android 16 Back (keys and the dispatcher) closes
     * it once and pops nothing.
     */
    @Test
    fun itemMenuClosesOnceOnAndroid16Back() {
        menu = true
        idle()
        android16Back()
        assertEquals(1, menuDismissals)
        assertFalse(menu)
        assertOnSettings()
    }

    /**
     * video-card-menu AC-16: a menu whose "Go to channel" entry is busy does not block Back: one Android 16 Back
     * (keys and the dispatcher) closes it once (which cancels the lookup) and pops nothing.
     */
    @Test
    fun busyItemMenuClosesOnceOnAndroid16Back() {
        busyMenu = true
        idle()
        android16Back()
        assertEquals(1, busyMenuDismissals)
        assertFalse(busyMenu)
        assertOnSettings()
    }

    private fun assertOnPlayerLike() =
        assertTrue(nav.currentDestination?.hasRoute<SearchRoute>() == true, "still on the screen, nothing popped")

    /** A screen's own Back step runs before the NavHost pops; once it is done, Back pops. */
    @Test
    fun dispatcherBackRunsTheScreenStepBeforeTheNavHost() {
        nav.navigate(SearchRoute)
        idle()
        screenStep = true
        idle()
        back()
        assertEquals(1, screenSteps)
        assertOnPlayerLike()
        back()
        assertEquals(1, screenSteps, "no step left: not called again")
        assertOnSettings()
    }

    /** remote-control §3.8: the pairing prompt stays above a screen step; its guard is not bypassed through it. */
    @Test
    fun pairingPromptTakesDispatcherBackBeforeAScreenStep() {
        nav.navigate(SearchRoute)
        idle()
        screenStep = true
        prompt("r3")
        back()
        assertEquals(emptyList(), remote.calls, "early Back does nothing")
        assertEquals(0, screenSteps, "the screen below the prompt gets no Back")
        pass(GUARD_PASSED)
        back()
        assertEquals(listOf("dismiss:r3"), remote.calls)
        assertEquals(0, screenSteps)
        assertOnPlayerLike()
        remote.pairingRequests.value = emptyList() // The runtime drops a dismissed request.
        idle()
        back()
        assertEquals(1, screenSteps, "with the prompt gone, the screen step runs")
    }

    /** A covered entry (CREATED) never takes Back: the top route pops. */
    @Test
    fun aCoveredScreenNeverTakesDispatcherBack() {
        nav.navigate(SearchRoute)
        idle()
        screenStep = true
        nav.navigate(HomeRoute)
        idle()
        back()
        assertEquals(0, screenSteps)
        assertOnPlayerLike()
    }

    private companion object {
        /** Past `PromptInputGuard` (1 s). */
        const val GUARD_PASSED = 1_300L
        const val FRAMES_MS = 100L
    }
}
