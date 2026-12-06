package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.topLevelDestination
import tv.telvy.data.youtube.api.PlaybackHistory
import java.nio.file.Files
import kotlin.test.AfterTest

/** Shared setup for TelvyApp UI tests: Koin with test doubles, a sized TelvyApp and navigation helpers. */
@OptIn(ExperimentalTestApi::class)
@Suppress("UnnecessaryAbstractClass") // Base for the TelvyApp UI test classes; never run on its own.
abstract class TelvyAppUiTest {
    /**
     * Deleted at JVM exit, not after each test: SQLDelight's JdbcSqliteDriver opens a connection per query and its
     * close() is a no-op, so a query still running in a cancelled screen scope after tearDown would recreate an empty
     * telvy.db in a deleted-but-not-yet-removed dir and fail with "no such table".
     */
    private val dir = Files.createTempDirectory("telvy-ui").toFile().also { dir ->
        Runtime.getRuntime().addShutdownHook(Thread { dir.deleteRecursively() })
    }
    protected lateinit var nav: NavHostController

    protected fun start(vararg extra: Module, fakeYouTube: Boolean = true) {
        startKoin { modules(appModules(testModule(dir, fakeYouTube), noHistoryModule, *extra)) }
    }

    /**
     * Player and Library tests run without playback history, resolved synchronously, unless a test binds its own
     * (library AC-27, AC-32).
     */
    private val noHistoryModule = module {
        single<PlaybackHistory> { PlaybackHistory.None }
        single { PlaybackHistoryLoader(null) { get<PlaybackHistory>() } }
    }

    @AfterTest
    fun tearDown() {
        stopKoin()
    }

    protected fun ComposeUiTest.app(deviceType: DeviceType, width: Dp, height: Dp) {
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(width, height)) {
                TelvyApp(deviceType = deviceType, navController = nav)
            }
        }
        waitForIdle()
    }

    protected fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    protected fun ComposeUiTest.item(destination: TopLevelDestination): SemanticsNodeInteraction =
        onNodeWithTag(navigationItemTestTag(destination))

    protected fun ComposeUiTest.currentDestination(): TopLevelDestination? =
        runOnIdle { nav.currentDestination.topLevelDestination() }
}
