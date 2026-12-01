package tv.telvy.feature.settings

import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.ui.component.LocalScreenBack
import tv.telvy.core.ui.component.ScreenBackHandlers
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * settings-feature AC-43/AC-45 and screens-restyle §3.1 "Platform Back": on Android 16+ with targetSdk ≥ 36 the
 * remote's Back reaches the app only through `OnBackPressedDispatcher`. Back from the TV pane still returns focus to
 * the section list, and Back from a license text still returns to the list, before a further Back leaves. D-pad keys
 * are real key events (they still arrive that way); only Back goes through the dispatcher. The bridge mirrors
 * `:app:shared`'s `PlatformBackHandler`; a callback added first stands in for the NavHost.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp")
class SettingsDispatcherBackTest {
    private lateinit var activity: ComponentActivity
    private val events = mutableListOf<String>()

    @Before
    fun start() {
        // Window focus, so the screens' initial focus requests (and D-pad key events) reach Compose.
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().windowFocusChanged(true).get()
        activity.onBackPressedDispatcher.addCallback(
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    events += "navHostPop"
                }
            },
        )
    }

    private fun show(content: @Composable () -> Unit) {
        activity.setContent {
            val screens = remember { ScreenBackHandlers() }
            CompositionLocalProvider(LocalScreenBack provides screens) {
                TelvyRoot(deviceType = DeviceType.Tv) { content() }
                if (screens.isActive) BackHandler { screens.handleBack() }
            }
        }
        idle()
    }

    /** Runs posted work and a few frames (initial focus is requested after the first frame). */
    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAMES_MS))

    private fun key(code: Int) {
        val view = activity.window.decorView
        check(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)))
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        idle()
    }

    private fun back() {
        activity.onBackPressedDispatcher.onBackPressed()
        idle()
    }

    /** AC-45: Back from the pane focuses the section (stays in Settings); Back from the section list leaves. */
    @Test
    fun dispatcherBackFromThePaneReturnsToTheSectionList() {
        val fixture = UiFixture()
        show { SettingsScreen(fixture.viewModel, onNavigate = {}) }
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        back()
        assertEquals(emptyList(), events, "Back from the pane stays in Settings")
        back()
        assertEquals(listOf("navHostPop"), events, "Back from the section list leaves Settings")
    }

    /** AC-43: Back from an open license text returns to the list; Back from the list leaves. */
    @Test
    fun dispatcherBackFromALicenseTextReturnsToTheList() {
        val entries = listOf(LicenseEntry("Alpha", "1", listOf("MIT"), "MIT text", null))
        show { LicensesContent(entries, onBack = { events += "onBack" }, initialOpen = 0) }
        back()
        assertEquals(emptyList(), events, "Back from the text stays on Licenses")
        back()
        assertEquals(listOf("navHostPop"), events, "Back from the list leaves Licenses")
    }

    private companion object {
        const val FRAMES_MS = 100L
    }
}
