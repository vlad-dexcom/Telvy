package tv.telvy.app

import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.SettingsRoute
import tv.telvy.core.settings.SettingKey
import tv.telvy.core.settings.Settings
import tv.telvy.core.testing.FakeClock
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.updater.UpdateService
import tv.telvy.data.youtube.api.VideoDetails
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.feature.player.PlaybackDefaults
import tv.telvy.feature.player.PlayerArgs
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.feature.player.PlayerScreen
import tv.telvy.feature.player.PlayerViewModel
import tv.telvy.feature.player.SegmentSkipSource
import tv.telvy.player.api.FrameRateController
import tv.telvy.player.api.NoOpFrameRateController
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.ui.ScaleMode
import tv.telvy.player.api.ui.VideoSurfaceRenderer
import tv.telvy.player.testing.FakePlayerController
import tv.telvy.player.testing.PlayerFixtures
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * progressive-seek AC-7 (§3.3 rule 5) on Android 16+: one Back press during a hold, delivered as KeyDown/KeyUp **and**
 * through `OnBackPressedDispatcher` (as `ModalBackDispatcherTest.android16Back`), with the overlay hidden, only
 * cancels the scrub: no seek, the overlay stays hidden and the player route stays on top (`BackPressTracker` makes it
 * one Back). A second, separate Back leaves the player as today.
 */
@RunWith(RobolectricTestRunner::class)
class PlayerSeekBackDispatcherTest {
    private val controller = FakePlayerController()
    private val store = ViewModelStore()
    private lateinit var viewModel: PlayerViewModel
    private lateinit var activity: ComponentActivity
    private lateinit var nav: NavHostController

    private val engine = object : PlayerEngine {
        override fun createController(): PlayerController = controller
        override val surfaceRenderer: VideoSurfaceRenderer = object : VideoSurfaceRenderer {
            @androidx.compose.runtime.Composable
            override fun VideoSurface(controller: PlayerController, modifier: Modifier, scaleMode: ScaleMode) = Unit
        }
        override val frameRateController: FrameRateController = NoOpFrameRateController
        override val defaults = PlaybackDefaults(allowSoftwareDecoding = true, preferHdr = false)
    }

    /** Defaults only; the player reads its preferences once. */
    private val settings = object : Settings {
        override fun <T> observe(key: SettingKey<T>): Flow<T> = flowOf(key.default)
        override suspend fun <T> get(key: SettingKey<T>): T = key.default
        override suspend fun <T> set(key: SettingKey<T>, value: T) = Unit
        override suspend fun reset(key: SettingKey<*>) = Unit
    }

    @Before
    fun start() {
        startKoin {
            modules(updateUiModule, module { single<UpdateService> { UpdateService.Disabled } })
        }
        val video = Fixtures.video.copy(
            id = PlayerFixtures.videoId,
            thumbnails = listOf(Thumbnail("https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg", 1280, 720)),
        )
        val source = FakeYouTubeSource().apply {
            videoDetailsResult = AppResult.Success(
                VideoDetails(video, "", null, Fixtures.channel, emptyList(), null, emptyList(), false),
            )
            streamsResult = AppResult.Success(PlayerFixtures.streamInfo())
        }
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().windowFocusChanged(true).get()
        viewModel = ViewModelProvider.create(
            store,
            viewModelFactory {
                initializer {
                    PlayerViewModel(
                        PlayerArgs(PlayerFixtures.videoId, null, kotlin.time.Duration.ZERO),
                        source,
                        engine,
                        settings,
                        SegmentSkipSource.None,
                        FakeClock(Instant.fromEpochSeconds(1_800_000_000)),
                    )
                }
            },
        )[PlayerViewModel::class]
        activity.setContent {
            nav = rememberNavController()
            TelvyAppContent(Modifier, DeviceType.Tv, nav) {
                composable<HomeRoute> { BasicText("home") }
                composable<SettingsRoute> { BasicText("settings") }
                composable<PlayerRoute> {
                    PlayerScreen(
                        viewModel = viewModel,
                        surfaceRenderer = engine.surfaceRenderer,
                        onNavigate = {},
                        onOpenChannel = {},
                        onBack = { nav.popBackStack() },
                    )
                }
            }
        }
        idle()
        nav.navigate(SettingsRoute)
        idle()
        nav.navigate(PlayerRoute(PlayerFixtures.videoId.value))
        frames()
        controller.becomeReady()
        controller.setDuration(2.hours)
        controller.advanceTo(10.minutes)
        viewModel.hideOverlay()
        frames()
    }

    @After
    fun stop() {
        store.clear()
        stopKoin()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun frames(millis: Long = FRAMES_MS) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private fun key(action: Int, code: Int) = activity.dispatchKeyEvent(KeyEvent(action, code))

    /** One Android 16 Back press: KeyDown, the dispatcher's callback, KeyUp (as `ModalBackDispatcherTest`). */
    private fun android16Back() {
        assertTrue(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK), "app has focus")
        activity.onBackPressedDispatcher.onBackPressed()
        key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)
        frames()
    }

    private fun onPlayer() = nav.currentDestination?.hasRoute<PlayerRoute>() == true

    private fun seeks() = controller.commands.filter { it.startsWith("seek") }

    @Test
    fun progressiveSeekAc7Android16BackDuringAHoldOnlyCancels() {
        assertTrue(onPlayer())
        assertTrue(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT), "the player root has focus")
        frames(HOLD_MS)
        assertTrue(assertNotNull(viewModel.scrub.value).holding)

        android16Back()
        assertNull(viewModel.scrub.value, "the scrub is cancelled")
        key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT)
        frames()
        assertEquals(emptyList(), seeks(), "no seek")
        assertFalse(viewModel.state.value.overlayVisible, "the overlay stays hidden")
        assertTrue(onPlayer(), "the player route is still on top")

        android16Back()
        assertTrue(nav.currentDestination?.hasRoute<SettingsRoute>() == true, "a separate Back leaves the player")
        assertEquals(emptyList(), seeks())
    }

    private companion object {
        const val FRAMES_MS = 100L
        const val HOLD_MS = 2_000L
    }
}
