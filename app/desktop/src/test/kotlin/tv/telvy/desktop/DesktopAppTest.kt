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
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okio.Path
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.test.verify.verify
import tv.telvy.app.AppInfo
import tv.telvy.app.Distribution
import tv.telvy.app.PlayerEngineLoader
import tv.telvy.app.appModules
import tv.telvy.core.crash.LocalCrashLogWriter
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.security.SecureStorage
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.data.updater.AppVersion
import tv.telvy.data.updater.OsSignatureStatus
import tv.telvy.data.updater.ReleaseInfo
import tv.telvy.data.updater.UpdateService
import tv.telvy.data.updater.UpdateState
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.desktop.crash.createDesktopCrash
import tv.telvy.feature.player.PlaybackDefaults
import tv.telvy.feature.player.PlayerArgs
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.feature.player.UnavailablePlayerEngine
import tv.telvy.feature.settings.BackupCrypto
import tv.telvy.feature.settings.SettingsEnvironment
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalTestApi::class)
class DesktopAppTest {
    private val logDir = java.nio.file.Files.createTempDirectory("telvy-logs")
    private val desktopAppModule = desktopAppModule(createDesktopCrash(logDir, "test").reporting)

    @AfterTest
    fun tearDown() {
        stopKoin()
        System.clearProperty("telvy.debug")
        logDir.toFile().deleteRecursively()
    }

    /** AC-10 (app-shells and crash-reporting): Koin verify() passes for appModules() on Desktop. */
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
                // DesktopCrashReporting is created before Koin (crash-reporting §3.4).
                LocalCrashLogWriter::class,
                CoroutineScope::class,
                // HomeViewModel's categories parameter has a default value.
                List::class,
                // features-public: route arguments passed as Koin parameters (VideoRoute, PlayerRoute,
                // ChannelRoute, PlaylistRoute).
                VideoId::class,
                PlayerArgs::class,
                ChannelId::class,
                PlaylistId::class,
                // PlayerEngineLoader: the background dispatcher and the factory lambda.
                CoroutineContext::class,
                Function0::class,
                // home-personalized §3.6: HomeViewModel's auth/youtube resolvers (suspend lambdas, resolved on IO).
                Function1::class,
                // settings-feature: the environment is built from AppInfo; SettingsBackup's crypto has a default.
                SettingsEnvironment::class,
                BackupCrypto::class,
            ),
        )
    }

    /**
     * features-public AC-38 / AC-42: without verified mpv natives (none in tests) Desktop binds UnavailablePlayerEngine
     * with the Desktop defaults, and the app's loader is the background one (libmpv loads off the UI thread).
     */
    @Test
    fun featuresAc38DesktopBindsUnavailablePlayerEngine() {
        val koin = startKoin { modules(appModules(desktopAppModule)) }.koin
        assertSame(UnavailablePlayerEngine, koin.get<PlayerEngine>())
        assertEquals(
            PlaybackDefaults(allowSoftwareDecoding = true, preferHdr = false),
            koin.get<PlayerEngine>().defaults
        )
        val engine = koin.get<PlayerEngineLoader>().start()
        val loaded = runBlocking { withTimeout(5.seconds) { engine.filterNotNull().first() } }
        assertSame(UnavailablePlayerEngine, loaded)
    }

    /** updater AC-26: the shell exits only once the installer was handed off (state Installing). */
    @Test
    fun updaterAc26ExitsAfterInstallerHandOff() = runTest {
        val state = MutableStateFlow<UpdateState>(UpdateState.Idle)
        val service = object : UpdateService by UpdateService.Disabled {
            override val state = state
        }
        val waiting = backgroundScope.launch { awaitInstallerHandOff(service) }
        testScheduler.runCurrent()
        state.value = UpdateState.ReadyToInstall(
            ReleaseInfo(AppVersion(1, 3, 0), "", 1),
            OsSignatureStatus.NotAvailable,
        )
        testScheduler.runCurrent()
        assertFalse(waiting.isCompleted)
        state.value = UpdateState.Installing
        testScheduler.runCurrent()
        assertTrue(waiting.isCompleted)
    }

    /** app-shells AC-11 with the real updater: composing the app does not create the HttpClient. */
    @Test
    fun updaterKeepsStartupFreeOfHttpClient() = runComposeUiTest {
        var created = false
        startKoin {
            modules(
                appModules(
                    desktopAppModule,
                    module {
                        single<SecureStorage> { InMemorySecureStorage() }
                        single<YouTubeSource> { FakeYouTubeSource() }
                        single<HttpClient> {
                            created = true
                            error("HttpClient must not be created at startup")
                        }
                    },
                ),
            )
        }
        setContent { Box(Modifier.requiredSize(1280.dp, 800.dp)) { TelvyWindowContent() } }
        waitForIdle()
        assertFalse(created)
    }

    /** updater AC-30: Desktop binds the real updater (unconfigured: no key and a "dev" version). */
    @Test
    fun updaterAc30DesktopBindsUpdater() {
        val service = startKoin { modules(appModules(desktopAppModule)) }.koin.get<UpdateService>()
        assertEquals(UpdateState.NotConfigured, service.state.value)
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
        // Test doubles for the keyring and YouTube; nothing else is created at startup (AC-11).
        startKoin {
            modules(
                appModules(
                    desktopAppModule,
                    module {
                        single<SecureStorage> { InMemorySecureStorage() }
                        single<YouTubeSource> { FakeYouTubeSource() }
                    },
                ),
            )
        }
        var title = ""
        setContent {
            title = windowTitle()
            Box(Modifier.requiredSize(1280.dp, 800.dp)) { TelvyWindowContent() }
        }
        waitForIdle()
        assertEquals("Telvy", title)
        // The selected menu item and the real Home screen (features-public AC-23; the fake source has no trending
        // videos, so Home shows its empty state).
        onAllNodesWithText("Home").assertCountEquals(1)
        onNode(isSelected()).assertTextEquals("Home")
        onAllNodesWithText("Nothing to show right now.").assertCountEquals(1)
    }
}
