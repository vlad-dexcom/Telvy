package tv.telvy.app

import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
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
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.data.updater.UpdateService
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * navigation-restyle §3.7 (AC-25) with Android's key dispatch: Compose on Android turns an unconsumed Back key into
 * `moveFocus(Exit)`, which focuses the nearest focusable ancestor. At the start destination that must not be the
 * (invisible) app root: the D-pad would then find no target. The Back reaches the platform instead (app-shells §7
 * decision 5: the activity finishes).
 */
@RunWith(RobolectricTestRunner::class)
class RootFocusBackTest {
    private lateinit var activity: ComponentActivity
    private val focused = mutableSetOf<String>()

    @Before
    fun start() {
        startKoin { modules(updateUiModule, module { single<UpdateService> { UpdateService.Disabled } }) }
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().windowFocusChanged(true).get()
        activity.setContent {
            TelvyAppContent(Modifier, DeviceType.Tv, rememberNavController()) {
                composable<HomeRoute> {
                    Column {
                        Target("home-a", Modifier.initialFocus(remember { FocusRequester() }))
                        Target("home-b")
                    }
                }
            }
        }
        frames()
    }

    @After
    fun stop() = stopKoin()

    @Composable
    private fun Target(tag: String, modifier: Modifier = Modifier) {
        Box(modifier.size(100.dp).onFocusChanged { if (it.isFocused) focused += tag else focused -= tag }.focusable())
    }

    private fun frames() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAMES_MS))

    private fun key(code: Int, action: Int) {
        activity.dispatchKeyEvent(KeyEvent(action, code))
        frames()
    }

    @Test
    fun ac25BackAtTheStartDestinationFinishesInsteadOfFocusingTheAppRoot() {
        assertEquals(setOf("home-a"), focused)
        key(KeyEvent.KEYCODE_BACK, KeyEvent.ACTION_DOWN)
        assertEquals(setOf("home-a"), focused, "focus did not move to the invisible app root")
        key(KeyEvent.KEYCODE_BACK, KeyEvent.ACTION_UP)
        assertTrue(activity.isFinishing, "the platform handled Back: the activity finishes")
    }

    private companion object {
        const val FRAMES_MS = 100L
    }
}
