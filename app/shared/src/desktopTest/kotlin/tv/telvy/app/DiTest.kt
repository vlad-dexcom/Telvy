package tv.telvy.app

import coil3.ImageLoader
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import okio.Path.Companion.toOkioPath
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.mp.KoinPlatform
import tv.telvy.core.common.AppDirectories
import tv.telvy.core.common.DefaultDispatcherProvider
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.database.TelvyDatabase
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.settings.DataStoreSettings
import tv.telvy.core.settings.Settings
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Clock

class DiTest {
    private val dir = Files.createTempDirectory("telvy-di").toFile()

    @AfterTest
    fun tearDown() {
        stopKoin()
        Log.minLevel = LogLevel.Warn
        dir.deleteRecursively()
    }

    /** AC-12: stopKoin() closes the HttpClient and the SQL driver and cancels the app CoroutineScope. */
    @Test
    fun ac12StopKoinClosesResources() {
        val koin = startKoin { modules(appModules(testModule(dir))) }.koin
        val client = koin.get<HttpClient>()
        val handle = koin.get<DatabaseHandle>()
        assertSame(handle.database, koin.get<TelvyDatabase>())
        koin.get<TelvyDatabase>().searchHistoryQueries.record("q", 1)
        val scope = koin.get<CoroutineScope>(AppScope)
        assertTrue(client.coroutineContext.job.isActive)
        assertTrue(scope.isActive)

        stopKoin()

        assertFalse(client.coroutineContext.job.isActive)
        assertFalse(scope.isActive)
        assertTrue(handle.isClosed)
    }

    /** AC-10 (common part): core definitions resolve to the documented implementations. */
    @Test
    fun ac10CoreDefinitionsResolve() {
        val koin = startKoin { modules(appModules(testModule(dir))) }.koin
        assertSame(DefaultDispatcherProvider, koin.get<DispatcherProvider>())
        assertSame(Clock.System, koin.get<Clock>())
        assertEquals("Telvy/1.2.3", koin.get<NetworkConfig>().userAgent)
        assertIs<DataStoreSettings>(koin.get<Settings>())
        assertSame(koin.get<Settings>(), KoinPlatform.getKoin().get<Settings>())
    }

    /** AC-13: configureLogging(false) → Warn, configureLogging(true) → Debug. */
    @Test
    fun ac13ConfigureLogging() {
        configureLogging(true)
        assertEquals(LogLevel.Debug, Log.minLevel)
        configureLogging(false)
        assertEquals(LogLevel.Warn, Log.minLevel)
    }

    /** features-public §3.10 / AC-5: the Coil loader uses a dedicated plain client and the per-OS cache directory. */
    @Test
    fun imageLoaderUsesADedicatedPlainClientAndTheCacheDir() {
        val koin = startKoin { modules(appModules(testModule(dir))) }.koin
        val imageClient = koin.get<HttpClient>(ImageHttpClient)
        assertNotSame(koin.get<HttpClient>(GoogleApiHttpClient), imageClient)
        assertNotSame(koin.get<HttpClient>(), imageClient)
        val loader = koin.get<ImageLoader>()
        assertEquals(AppDirectories.cacheDir.resolve("images").toOkioPath(), loader.diskCache?.directory)
        stopKoin()
        assertFalse(imageClient.coroutineContext.job.isActive)
    }
}
