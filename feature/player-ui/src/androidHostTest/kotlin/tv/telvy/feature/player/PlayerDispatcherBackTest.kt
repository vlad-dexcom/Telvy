package tv.telvy.feature.player

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.ui.component.LocalScreenBack
import tv.telvy.core.ui.component.ScreenBackHandlers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * features-public §3.7.4 / screens-restyle §3.1 "Platform Back": on Android 16+ with targetSdk ≥ 36 Back never
 * arrives as a key event, only through `OnBackPressedDispatcher`. Drives Back exactly that way: the player still
 * closes its menu (submenu → Main → closed), then hides the overlay, and only then lets the screen below pop.
 * The bridge mirrors `:app:shared`'s `PlatformBackHandler`; a callback added first stands in for the NavHost.
 */
@RunWith(RobolectricTestRunner::class)
class PlayerDispatcherBackTest {
    private lateinit var activity: ComponentActivity
    private lateinit var h: PlayerHarness
    private val events = mutableListOf<String>()

    @Before
    fun start() {
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.onBackPressedDispatcher.addCallback(
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    events += "navHostPop"
                }
            },
        )
        h = PlayerHarness()
        activity.setContent {
            val screens = remember { ScreenBackHandlers() }
            CompositionLocalProvider(LocalScreenBack provides screens) {
                TelvyRoot(deviceType = DeviceType.Tv) {
                    PlayerScreen(
                        viewModel = h.viewModel,
                        surfaceRenderer = h.engine.surfaceRenderer,
                        onNavigate = {},
                        onOpenChannel = {},
                        onBack = { events += "onBack" },
                    )
                }
                if (screens.isActive) BackHandler { screens.handleBack() }
            }
        }
        idle()
        h.controller.becomeReady()
        idle()
    }

    @After
    fun stop() = h.clear()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun back() {
        activity.onBackPressedDispatcher.onBackPressed()
        idle()
    }

    private val state get() = h.viewModel.state.value

    /** AC-32 Back order (submenu → Main → closed → hide overlay → leave) for a dispatcher-only Back. */
    @Test
    fun dispatcherBackClosesMenuThenHidesOverlayBeforeLeaving() {
        h.viewModel.openMenu(PlayerMenu.Speed)
        idle()
        back()
        assertEquals(PlayerMenu.Main, state.menu, "submenu → Main")
        back()
        assertNull(state.menu, "Main → closed")
        assertTrue(state.overlayVisible)
        back()
        assertFalse(state.overlayVisible, "overlay hidden")
        assertEquals(emptyList(), events, "nothing left the player yet")
        back()
        assertEquals(listOf("navHostPop"), events, "with nothing to close, Back leaves the player")
    }
}
