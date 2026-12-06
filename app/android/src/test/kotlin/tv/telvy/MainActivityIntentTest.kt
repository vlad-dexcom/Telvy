package tv.telvy

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.navDeepLink
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.telvy.app.ExternalNavigation
import tv.telvy.app.OpenTvRemoteAction
import tv.telvy.app.PlayerActivityHolder
import tv.telvy.app.SenderOpenRequests
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.SearchRoute
import tv.telvy.core.ui.VideoBrandingProvider
import tv.telvy.data.updater.UpdateService
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.feature.home.HomeViewModel
import tv.telvy.feature.search.SearchRequests
import tv.telvy.feature.update.UpdateViewModel
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Security §3.5 / app-shells §3.3: MainActivity is exported but external intents cannot drive navigation.
 * A plain Application keeps the app graph out of these tests; TelvyApp resolves only the update UI at startup
 * (updater spec §3.3 banner + auto-check), bound here to the disabled updater, and the Home screen (features-public
 * AC-23), bound to a fake YouTube source, the video branding (third-party §3.6.3), bound to `None`, and the
 * external-search hand-offs (voice-search §3.5), empty.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MainActivityIntentTest {
    @BeforeTest
    fun startUpdateUi() {
        startKoin {
            modules(
                module {
                    viewModel { UpdateViewModel(UpdateService.Disabled) }
                    viewModel {
                        HomeViewModel(FakeYouTubeSource(), auth = { error("guest") }, youtube = { error("guest") })
                    }
                    single { PlayerActivityHolder() }
                    single { VideoBrandingProvider.None }
                    // voice-search §3.5: the in-memory hand-offs TelvyApp observes (nothing is posted here).
                    single { ExternalNavigation() }
                    single { SearchRequests() }
                    // remote-sender §3.13: the notification's OPEN_TV_REMOTE hand-off.
                    single { openRequests }
                },
            )
        }
    }

    private val openRequests = SenderOpenRequests()

    @AfterTest
    fun stopUpdateUi() {
        stopKoin()
    }

    private val hostile = Intent(Intent.ACTION_VIEW, Uri.parse(DEEP_LINK))
        .putExtra("android-support-nav:controller:deepLinkIds", intArrayOf(1, 2))
        .putExtra("payload", "x")

    @Test
    fun ac22IncomingIntentIsReplacedWithCleanLauncherIntent() {
        val controller = Robolectric.buildActivity(MainActivity::class.java, Intent(hostile)).setup()
        assertClean(controller.get().intent)

        controller.newIntent(Intent(hostile))
        assertClean(controller.get().intent)
    }

    @Test
    fun ac22DeepLinkIntentDoesNotChangeStartDestination() {
        // Control: an activity that keeps the intent is navigated by it.
        val unsafe = Robolectric.buildActivity(ComponentActivity::class.java, Intent(hostile)).create().get()
        assertTrue(startDestinationFor(unsafe).hasRoute(SearchRoute::class))

        val activity = Robolectric.buildActivity(MainActivity::class.java, Intent(hostile)).setup().get()
        assertTrue(startDestinationFor(activity).hasRoute(HomeRoute::class))
    }

    /**
     * remote-sender AC-S59: OPEN_TV_REMOTE posts one in-memory request (the app opens the remote only while a TV is
     * connected); with extras or data it behaves the same and the intent is still replaced; other actions post none.
     */
    @Test
    fun senderAcS59OpenTvRemoteReadsOnlyTheAction() {
        val controller = Robolectric.buildActivity(MainActivity::class.java, Intent(OpenTvRemoteAction)).setup()
        assertEquals(1, openRequests.pending.value)
        controller.newIntent(
            Intent(OpenTvRemoteAction, Uri.parse(DEEP_LINK)).putExtra("videoId", "aaaaaaaaaaa"),
        )
        assertEquals(2, openRequests.pending.value)
        assertClean(controller.get().intent)
        controller.newIntent(Intent(hostile))
        assertEquals(2, openRequests.pending.value)
    }

    /** What a NavController bound to [activity] shows after setting a graph that has a deep link to Search. */
    private fun startDestinationFor(activity: ComponentActivity) = NavHostController(activity).run {
        navigatorProvider.addNavigator(ComposeNavigator())
        graph = createGraph(startDestination = HomeRoute) {
            composable<HomeRoute> {}
            composable<SearchRoute>(deepLinks = listOf(navDeepLink { uriPattern = DEEP_LINK })) {}
        }
        currentDestination!!
    }

    private fun assertClean(intent: Intent) {
        assertEquals(Intent.ACTION_MAIN, intent.action)
        assertEquals(setOf(Intent.CATEGORY_LAUNCHER), intent.categories)
        assertNull(intent.data)
        assertNull(intent.extras)
        assertEquals(MainActivity::class.java.name, intent.component?.className)
    }

    private companion object {
        const val DEEP_LINK = "https://telvy.tv/search"
    }
}
