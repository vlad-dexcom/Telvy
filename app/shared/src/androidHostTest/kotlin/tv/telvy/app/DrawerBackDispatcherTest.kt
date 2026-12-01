package tv.telvy.app

import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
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
import org.robolectric.annotation.Config
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.SearchRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.navigateToTopLevel
import tv.telvy.core.ui.component.LocalScreenBack
import tv.telvy.core.ui.component.ScreenBackHandlers
import tv.telvy.core.ui.component.TelvyDialog
import tv.telvy.data.updater.UpdateService
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * navigation-restyle §3.8 with Android's Back delivery: the expanded TV drawer is a Back step on the key path (AC-32,
 * Android before 16) and on the platform dispatcher path (AC-33, Android 16+: keys and the dispatcher for one press),
 * after `ModalStack` and before the NavHost.
 */
@RunWith(RobolectricTestRunner::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion plus small Robolectric helpers.
@Config(qualifiers = "w960dp-h540dp")
class DrawerBackDispatcherTest {
    private lateinit var activity: ComponentActivity
    private lateinit var nav: NavHostController
    private val focused = mutableSetOf<String>()
    private var dialog by mutableStateOf(false)
    private var dialogDismissals by mutableIntStateOf(0)
    private lateinit var screenBack: ScreenBackHandlers

    @Before
    fun start() {
        startKoin { modules(updateUiModule, module { single<UpdateService> { UpdateService.Disabled } }) }
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().windowFocusChanged(true).get()
        activity.setContent {
            nav = rememberNavController()
            TelvyAppContent(Modifier, DeviceType.Tv, nav, overlay = { screenBack = LocalScreenBack.current }) {
                composable<HomeRoute> { Targets("home") }
                composable<SearchRoute> {
                    Targets("search", initial = false)
                    if (dialog) {
                        val ok = remember { FocusRequester() }
                        TelvyDialog("Sign out?", ok, onDismissRequest = {
                            dialogDismissals++
                            dialog = false
                        }) {
                            TelvyButton(onClick = {}, modifier = Modifier.focusRequester(ok)) { TelvyText("OK") }
                        }
                    }
                }
            }
        }
        frames()
    }

    @After
    fun stop() = stopKoin()

    @Composable
    private fun Targets(prefix: String, initial: Boolean = true) {
        Column {
            Target("$prefix-a", if (initial) Modifier.initialFocus(remember { FocusRequester() }) else Modifier)
            Target("$prefix-b")
        }
    }

    @Composable
    private fun Target(tag: String, modifier: Modifier = Modifier) {
        Box(modifier.size(100.dp).onFocusChanged { if (it.isFocused) focused += tag else focused -= tag }.focusable())
    }

    private fun frames() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAMES_MS))
        layoutPass()
    }

    /** Robolectric draws nothing, so Compose relayouts (a new destination) need an explicit View layout pass. */
    private fun layoutPass() {
        val view = activity.window.decorView
        // Force flags from the AndroidComposeView up, so its onMeasure/onLayout run measureAndLayout.
        var leaf: View = view
        while (leaf is ViewGroup && leaf.childCount > 0) leaf = leaf.getChildAt(0)
        leaf.requestLayout()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(view.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(view.height, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, view.width, view.height)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Search shown with its transition finished (the NavHost crossfade). */
    private fun toSearch() {
        nav.navigateToTopLevel(TopLevelDestination.Search)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(TRANSITION_MS))
        layoutPass()
    }

    private fun key(code: Int, action: Int) {
        activity.dispatchKeyEvent(KeyEvent(action, code))
        frames()
    }

    private fun press(code: Int) {
        key(code, KeyEvent.ACTION_DOWN)
        key(code, KeyEvent.ACTION_UP)
    }

    /** As an Android 16+ device delivers Back with focus in the app: KeyDown, the platform callback, KeyUp. */
    private fun android16Back() {
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)), "app has focus")
        activity.onBackPressedDispatcher.onBackPressed()
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        frames()
    }

    private fun onSearch() = nav.currentDestination?.hasRoute<SearchRoute>() == true

    /** Left: focus leaves the content (or the root) for the drawer. */
    private fun openDrawer() {
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertTrue(focused.isEmpty(), "focus is in the drawer, not in the content: $focused")
    }

    /** The drawer is expanded exactly while its platform Back step is active (no other step in this app). */
    private fun drawerOpen(): Boolean = screenBack.isActive

    /** AC-32: at Home with the drawer expanded, Back focuses the content and does not finish; the next Back does. */
    @Test
    fun ac32BackAtHomeClosesTheDrawerThenExits() {
        assertEquals(setOf("home-a"), focused)
        openDrawer()
        assertTrue(drawerOpen(), "Left opened the drawer")
        press(KeyEvent.KEYCODE_BACK)
        assertEquals(setOf("home-a"), focused, "Back returned focus to the content")
        assertFalse(activity.isFinishing, "the first Back only closed the drawer")
        press(KeyEvent.KEYCODE_BACK)
        assertTrue(activity.isFinishing, "the second Back exits (AC-25)")
    }

    /** AC-33: an Android 16 Back on Search closes the drawer once without popping; the next press pops to Home. */
    @Test
    fun ac33Android16BackClosesTheDrawerThenPops() {
        toSearch()
        // Search focuses nothing: the root holds focus and Left opens the drawer (§3.8 safety net).
        assertTrue(focused.isEmpty())
        openDrawer()
        assertTrue(drawerOpen(), "Left opened the drawer")
        android16Back()
        assertTrue(onSearch(), "nothing popped")
        assertEquals(1, focused.size, "the drawer closed to the content: $focused")
        assertFalse(drawerOpen())
        android16Back()
        assertTrue(nav.currentDestination?.hasRoute<HomeRoute>() == true, "the next press pops to Home")
    }

    /** AC-33: a dialog shown while focus was in the drawer takes the first Back (ModalStack first). */
    @Test
    fun ac33DialogShownOverTheDrawerTakesBackFirst() {
        toSearch()
        openDrawer()
        assertTrue(drawerOpen(), "the drawer's Back step is active under the dialog")
        dialog = true
        frames()
        // Past the dialog's Back guard.
        Thread.sleep(GUARD_MS)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(GUARD_MS))
        android16Back()
        assertEquals(1, dialogDismissals)
        assertTrue(onSearch(), "nothing popped")
    }

    private companion object {
        const val FRAMES_MS = 100L
        const val GUARD_MS = 1_100L
        const val TRANSITION_MS = 1_000L
    }
}
