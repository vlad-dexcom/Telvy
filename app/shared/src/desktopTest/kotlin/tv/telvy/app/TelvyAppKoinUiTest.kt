package tv.telvy.app

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.ktor.client.HttpClient
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.module
import org.koin.dsl.onClose
import tv.telvy.core.database.TelvyDatabase
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.SearchRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.navigateToTopLevel
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.core.security.SecureStorage
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import java.util.Collections
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class TelvyAppKoinUiTest : TelvyAppUiTest() {
    /** AC-9: a koinViewModel() is scoped to its back stack entry and cleared after the entry is popped. */
    @Test
    fun ac9ViewModelScopedToBackStackEntry() = runComposeUiTest {
        CountingViewModel.cleared = 0
        start(module { viewModelOf(::CountingViewModel) })
        val seen = mutableListOf<CountingViewModel>()
        var tick by mutableIntStateOf(0)
        setContent {
            nav = rememberNavController()
            TelvyRoot(deviceType = DeviceType.Desktop) {
                NavHost(nav, startDestination = HomeRoute) {
                    composable<HomeRoute> {}
                    composable<SearchRoute> {
                        val vm = koinViewModel<CountingViewModel>()
                        if (tick >= 0) seen += vm
                    }
                }
            }
        }
        runOnIdle { nav.navigateToTopLevel(TopLevelDestination.Search) }
        waitForIdle()
        repeat(3) {
            tick++
            waitForIdle()
        }
        assertEquals(1, seen.distinct().size)
        assertEquals(0, CountingViewModel.cleared)
        runOnIdle { nav.popBackStack() }
        waitForIdle()
        assertEquals(1, CountingViewModel.cleared)
    }

    /**
     * AC-11: starting Koin and composing TelvyApp creates no SecureStorage, HttpClient or TelvyDatabase; neither does
     * visiting the destinations, except that Search opens the database for its local history (features-public §3.5)
     * and Library reads the account state and the local watch history (library §3.8, TelvyAppLibraryUiTest),
     * and Settings reads the accounts and the SponsorBlock categories (settings-feature, TelvyAppSettingsUiTest).
     */
    @Test
    fun ac11StartupCreatesNoIoResources() = runComposeUiTest {
        val created = mutableListOf<String>()
        start(
            module {
                single<SecureStorage> { created.record("SecureStorage") }
                single<HttpClient> { created.record("HttpClient") }
                single<TelvyDatabase> { created.record("TelvyDatabase") }
            },
        )
        app(DeviceType.Desktop, 1024.dp, 768.dp)
        val readsData = setOf(TopLevelDestination.Search, TopLevelDestination.Library, TopLevelDestination.Settings)
        TopLevelDestination.entries.filter { it !in readsData }.forEach {
            item(it).performClick()
            waitForIdle()
        }
        assertEquals(emptyList(), created)
    }

    /**
     * AC-11 with the real youtubeModule (features-public review): starting Koin and composing Home create neither the
     * YouTube client nor the source on the main thread; both are created off it, once, by Home's first request.
     */
    @Test
    fun ac11YouTubeSourceIsCreatedOffTheMainThread() = runComposeUiTest {
        val created = Collections.synchronizedList(mutableListOf<String>())
        start(
            module {
                single<HttpClient>(YouTubeHttpClient) {
                    created += "client(main=${SwingUtilities.isEventDispatchThread()})"
                    createHttpClient(get<NetworkConfig>())
                } onClose { it?.close() }
                single<YouTubeSourceFactory> {
                    YouTubeSourceFactory { _, _ ->
                        created += "source(main=${SwingUtilities.isEventDispatchThread()})"
                        FakeYouTubeSource()
                    }
                }
            },
            fakeYouTube = false,
        )
        assertEquals(emptyList(), created.toList())
        app(DeviceType.Desktop, 1024.dp, 768.dp)
        waitUntil(timeoutMillis = 5_000) { created.size == 2 }
        waitForIdle()
        assertEquals(listOf("client(main=false)", "source(main=false)"), created.toList())
    }

    /** features-public AC-23: Search reads its history from the database but creates no SecureStorage/HttpClient. */
    @Test
    fun searchCreatesOnlyTheDatabase() = runComposeUiTest {
        val created = mutableListOf<String>()
        start(
            module {
                single<SecureStorage> { created.record("SecureStorage") }
                single<HttpClient> { created.record("HttpClient") }
            },
        )
        app(DeviceType.Desktop, 1024.dp, 768.dp)
        item(TopLevelDestination.Search).performClick()
        waitForIdle()
        assertEquals(emptyList(), created)
        assertEquals(TopLevelDestination.Search, currentDestination())
    }
}

class CountingViewModel : ViewModel() {
    override fun onCleared() {
        cleared++
    }

    companion object {
        var cleared: Int = 0
    }
}

private fun MutableList<String>.record(name: String): Nothing {
    add(name)
    error("$name must not be created at startup")
}
