package tv.telvy.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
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
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.model.Account
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.SettingsRoute
import tv.telvy.data.auth.AuthAccount
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.auth.DeviceFlowState
import tv.telvy.data.updater.UpdateService
import tv.telvy.feature.auth.AccountSwitcherViewModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * account-switcher AC-23 (Android 16+): the account picker is a modal layer, so a platform Back that arrives only
 * through `OnBackPressedDispatcher` (ModalStack.handleBack) closes it, switches nothing and pops nothing.
 */
@RunWith(RobolectricTestRunner::class)
class AccountSwitcherBackDispatcherTest {
    private val calls = mutableListOf<String>()

    /** Guest only: a press on the entry opens the picker instead of switching. */
    private val auth = object : AuthRepository {
        override val accounts = MutableStateFlow(emptyList<AuthAccount>())
        override val activeAccount = MutableStateFlow<Account?>(null)
        override val loadState = MutableStateFlow(AuthLoadState.Loaded)

        override suspend fun isSecureStorageAvailable(): Boolean = true

        override fun signIn(): Flow<DeviceFlowState> = emptyFlow()

        override suspend fun switchTo(accountId: String): AppResult<Unit> {
            calls += "switchTo"
            return AppResult.Success(Unit)
        }

        override suspend fun switchToGuest() {
            calls += "switchToGuest"
        }

        override suspend fun signOut(accountId: String): AppResult<Unit> = AppResult.Success(Unit)
    }

    @Suppress("InjectDispatcher") // The test double that keeps the switcher on the main looper.
    private val sameThread = object : DispatcherProvider {
        override val main: CoroutineDispatcher get() = Dispatchers.Unconfined
        override val io: CoroutineDispatcher get() = Dispatchers.Unconfined
        override val default: CoroutineDispatcher get() = Dispatchers.Unconfined
    }

    private lateinit var activity: ComponentActivity
    private lateinit var nav: NavHostController
    private lateinit var switcher: AccountSwitcherViewModel

    @Before
    fun start() {
        startKoin {
            modules(updateUiModule, module { single<UpdateService> { UpdateService.Disabled } })
        }
        switcher = AccountSwitcherViewModel(auth = { auth }, dispatchers = sameThread)
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().windowFocusChanged(true).get()
        activity.setContent {
            nav = rememberNavController()
            TelvyAppContent(Modifier, DeviceType.Tv, nav, accountSwitcher = switcher) {
                composable<HomeRoute> { BasicText("home") }
                // Focusable: the drawer's Back can return focus to the content (navigation-restyle §3.8).
                composable<SettingsRoute> { Box(Modifier.size(100.dp).focusable()) }
            }
        }
        idle()
        nav.navigate(SettingsRoute)
        idle()
    }

    @After
    fun stop() = stopKoin()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun onSettings() = nav.currentDestination?.hasRoute<SettingsRoute>() == true

    @Test
    fun ac23PlatformBackClosesThePicker() {
        switcher.cycle()
        idle()
        assertTrue(activity.onBackPressedDispatcher.hasEnabledCallbacks())
        activity.onBackPressedDispatcher.onBackPressed()
        idle()
        assertTrue(onSettings(), "the picker took Back: nothing popped")
        // navigation-restyle §3.8: focus is back on the entry, so the drawer is open and takes the next Back.
        activity.onBackPressedDispatcher.onBackPressed()
        idle()
        assertTrue(onSettings(), "the drawer took Back: nothing popped")
        // The picker and the drawer are closed: the next Back reaches the NavHost.
        activity.onBackPressedDispatcher.onBackPressed()
        idle()
        assertTrue(nav.currentDestination?.hasRoute<HomeRoute>() == true, "Back pops once the picker closed")
        assertEquals(emptyList(), calls)
    }
}
