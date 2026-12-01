package tv.telvy.feature.search

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.ui.component.LocalScreenBack
import tv.telvy.core.ui.component.ScreenBackHandlers
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * voice-search §3.2 / AC-7 and screens-restyle §3.1 "Platform Back": on Android 16+ with targetSdk ≥ 36 the remote's
 * Back reaches the app only through `OnBackPressedDispatcher`. Back while the voice panel is shown still cancels it
 * and stays on Search; the next Back leaves. The bridge mirrors `:app:shared`'s `PlatformBackHandler`; a callback
 * added first stands in for the NavHost.
 */
@RunWith(RobolectricTestRunner::class)
class SearchDispatcherBackTest {
    private lateinit var activity: ComponentActivity
    private val voice = FakeVoiceInput()
    private val viewModel = SearchViewModel(FakeYouTubeSource(), InMemoryHistory(), InMemorySettings(), voice)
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
        activity.setContent {
            val screens = remember { ScreenBackHandlers() }
            CompositionLocalProvider(LocalScreenBack provides screens) {
                TelvyRoot(deviceType = DeviceType.Tv) {
                    SearchScreen(viewModel, onOpenVideo = {}, onOpenChannel = {}, onOpenPlaylist = {})
                }
                if (screens.isActive) BackHandler { screens.handleBack() }
            }
        }
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun back() {
        activity.onBackPressedDispatcher.onBackPressed()
        idle()
    }

    @Test
    fun dispatcherBackCancelsTheVoicePanelBeforeLeavingSearch() {
        viewModel.startVoice()
        idle()
        assertTrue(viewModel.state.value.voice.hasPanel, "listening")
        back()
        assertFalse(viewModel.state.value.voice.hasPanel, "panel closed")
        assertEquals(1, voice.cancellations, "the listen session was cancelled")
        assertEquals(emptyList(), events, "still on Search")
        back()
        assertEquals(listOf("navHostPop"), events)
    }
}
