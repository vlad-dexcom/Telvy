package tv.telvy.app

import coil3.ImageLoader
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toOkioPath
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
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
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.feature.player.SegmentSkipSource
import tv.telvy.feature.player.UnavailablePlayerEngine
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

class DiTest {
    private val dir = Files.createTempDirectory("telvy-di").toFile()

    @AfterTest
    fun tearDown() {
        stopKoin()
        Log.minLevel = LogLevel.Warn
        dir.deleteRecursively()
    }

    /** third-party AC-25 (supersedes features-public AC-37's `None` binding): SegmentSkipSource is SponsorBlock. */
    @Test
    fun thirdPartyAc25SegmentSkipSourceIsSponsorBlock() {
        val koin = startKoin { modules(appModules(testModule(dir))) }.koin
        assertIs<SponsorBlockSegmentSkipSource>(koin.get<SegmentSkipSource>())
    }

    /**
     * features-public AC-42/AC-38: the default PlayerEngineLoader resolves the bound engine synchronously (in tests
     * the mpv natives are absent, so Desktop binds UnavailablePlayerEngine).
     */
    @Test
    fun featuresAc42DefaultLoaderResolvesTheBoundEngine() {
        val koin = startKoin { modules(appModules(testModule(dir))) }.koin
        assertSame(UnavailablePlayerEngine, koin.get<PlayerEngineLoader>().start().value)
        assertSame(koin.get<PlayerEngine>(), koin.get<PlayerEngineLoader>().engine.value)
    }

    /** features-public §3.10: the Desktop app loader creates the engine (libmpv) off the calling thread. */
    @Test
    fun featuresDesktopLoaderCreatesTheEngineInTheBackground() {
        val release = CountDownLatch(1)
        val engineThread = AtomicReference<Thread>()
        val koin = startKoin {
            modules(
                appModules(
                    testModule(dir),
                    module {
                        single<PlayerEngine> {
                            engineThread.set(Thread.currentThread())
                            release.await()
                            UnavailablePlayerEngine
                        }
                    },
                    desktopPlayerEngineLoaderModule,
                ),
            )
        }.koin
        val engine = koin.get<PlayerEngineLoader>().start()
        assertEquals(null, engine.value)
        release.countDown()
        val loaded = runBlocking { withTimeout(5.seconds) { engine.filterNotNull().first() } }
        assertSame(UnavailablePlayerEngine, loaded)
        assertNotSame(Thread.currentThread(), engineThread.get())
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

    /**
     * AC-13: configureLogging(false) → Warn, configureLogging(true) → Debug. remote-control AC-63: in release the
     * `Remote` tag (data layer, coordinator, settings) is logged at warn+ only.
     */
    @Test
    fun ac13ConfigureLogging() {
        configureLogging(true)
        assertEquals(LogLevel.Debug, Log.minLevel)
        configureLogging(false)
        assertEquals(LogLevel.Warn, Log.minLevel)
        val sink = RecordingLogSink()
        val previous = Log.sink
        Log.sink = sink
        try {
            Log.d("Remote") { "Ignored remote command: bogus" }
            Log.i("Remote") { "Remote control starting" }
            Log.w("Remote") { "Remote control stopped: IOException" }
            assertEquals(listOf(LogLevel.Warn), sink.entries.filter { it.tag == "Remote" }.map { it.level })
        } finally {
            Log.sink = previous
        }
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
