package tv.telvy.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import app.cash.sqldelight.db.SqlDriver
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import okio.Path
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.test.verify.verify
import tv.telvy.app.AppInfo
import tv.telvy.app.Distribution
import tv.telvy.app.appModules
import tv.telvy.core.security.SecureStorage
import tv.telvy.core.testing.InMemorySecureStorage
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@OptIn(ExperimentalTestApi::class)
class DesktopAppTest {
    @AfterTest
    fun tearDown() {
        stopKoin()
        System.clearProperty("telvy.debug")
    }

    /** AC-10: Koin verify() passes for appModules() on Desktop. */
    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun ac10DesktopGraphVerifies() {
        module { includes(appModules(desktopAppModule)) }.verify(
            extraTypes = listOf(
                // Constructor arguments that definitions build themselves rather than inject.
                String::class,
                Boolean::class,
                File::class,
                Path::class,
                Distribution::class,
                HttpClientEngine::class,
                HttpClientConfig::class,
                SqlDriver::class,
            ),
        )
    }

    /** AC-14: Desktop binds Distribution.Desktop; not debug unless -Dtelvy.debug=true. */
    @Test
    fun ac14DesktopBindsDesktopDistribution() {
        val info = startKoin { modules(desktopAppModule) }.koin.get<AppInfo>()
        assertEquals(Distribution.Desktop, info.distribution)
        assertFalse(info.isDebug)
        System.setProperty("telvy.debug", "true")
        assertEquals(true, isDebug())
    }

    /** AC-20: the window content renders Home on start; the window title is the localized app_name. */
    @Test
    fun ac20WindowRendersHomeWithLocalizedTitle() = runComposeUiTest {
        // Test doubles for the keyring; nothing else is created at startup (AC-11).
        startKoin {
            modules(appModules(desktopAppModule, module { single<SecureStorage> { InMemorySecureStorage() } }))
        }
        var title = ""
        setContent {
            title = windowTitle()
            Box(Modifier.requiredSize(1280.dp, 800.dp)) { TelvyWindowContent() }
        }
        waitForIdle()
        assertEquals("Telvy", title)
        // The selected menu item and the Home placeholder screen.
        onAllNodesWithText("Home").assertCountEquals(2)
        onNode(isSelected()).assertTextEquals("Home")
    }
}
