package tv.telvy.desktop.crash

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.koin.core.context.stopKoin
import org.koin.dsl.koinApplication
import tv.telvy.core.crash.CrashReporter
import tv.telvy.core.crash.CrashReporting
import tv.telvy.core.crash.CrashReportingCapability
import tv.telvy.core.settings.SettingKey
import tv.telvy.core.settings.Settings
import tv.telvy.desktop.DesktopCrashLogActions
import tv.telvy.desktop.desktopAppModule
import tv.telvy.feature.settings.CrashLogActions
import java.lang.Thread.UncaughtExceptionHandler
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DesktopCrashTest {
    private val logDir: Path = Files.createTempDirectory("telvy-logs")
    private var original: UncaughtExceptionHandler? = null
    private val received = CopyOnWriteArrayList<Pair<Throwable, Int>>()
    private val previous = UncaughtExceptionHandler { _, e -> received += e to crashFiles().size }

    private fun crashFiles(): List<Path> =
        logDir.resolve("crashes").let { if (Files.exists(it)) it.listDirectoryEntries("crash-*.log") else emptyList() }

    @BeforeTest
    fun setUp() {
        original = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(previous)
    }

    @AfterTest
    fun tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(original)
        stopKoin()
        logDir.toFile().deleteRecursively()
    }

    private class MapSettings : Settings {
        val values = MutableStateFlow(emptyMap<String, Any>())

        @Suppress("UNCHECKED_CAST")
        override fun <T> observe(key: SettingKey<T>): Flow<T> = values.map { (it[key.name] as T?) ?: key.default }

        override suspend fun <T> get(key: SettingKey<T>): T = observe(key).first()

        override suspend fun <T> set(key: SettingKey<T>, value: T) {
            values.value += key.name to value as Any
        }

        override suspend fun reset(key: SettingKey<*>) {
            values.value -= key.name
        }
    }

    private fun crashOnThread() =
        Thread { throw IllegalStateException("GET /x?access_token=SECRET") }.apply {
            start()
            join()
        }

    /**
     * AC-11 / §3.4 (main() order): before Koin binds settings, consent is unknown → nothing written after the
     * 500 ms timeout; once bound (default on), the log is written before the previously installed handler runs,
     * and that handler only gets a sanitized throwable.
     */
    @Test
    fun ac11MainInstallsHandlersBeforeKoinAndBindsSettingsLater() {
        val crash = createDesktopCrash(logDir, "1.0")
        crash.installHandlers()

        crashOnThread()
        assertEquals(0, received.single().second)

        crash.settings.bind(MapSettings())
        crashOnThread()
        val (throwable, filesWhenPreviousRan) = received.last()
        assertEquals(1, filesWhenPreviousRan)
        assertFalse("SECRET" in throwable.message!!)
        assertFalse("SECRET" in crashFiles().single().readText())
        assertTrue(crashFiles().single().readText().startsWith("Telvy 1.0 (Desktop)"))
    }

    /** §3.4: desktopAppModule binds the eagerly created instance as CrashReporting and CrashReporter. */
    @Test
    fun ac11DesktopModuleBindsTheEagerInstance() {
        val crash = createDesktopCrash(logDir, "1.0")
        val koin = koinApplication { modules(desktopAppModule(crash.reporting)) }.koin
        assertSame(crash.reporting, koin.get<CrashReporting>())
        assertSame<Any>(crash.reporting, koin.get<CrashReporter>())
        assertEquals(CrashReportingCapability.LocalLogs, koin.get<CrashReporting>().capability)
        assertEquals(logDir.resolve("crashes"), crash.reporting.localLogs.directory)
    }

    /** settings-feature AC-18: the bound CrashLogActions delegate to DesktopCrashReporting.localLogs. */
    @Test
    fun settingsAc18CrashLogActionsDelegateToLocalLogs() {
        val crash = createDesktopCrash(logDir, "1.0")
        crash.installHandlers()
        crash.settings.bind(MapSettings())
        val actions = koinApplication { modules(desktopAppModule(crash.reporting)) }.koin.get<CrashLogActions>()
        assertIs<DesktopCrashLogActions>(actions)
        assertEquals(0, runBlocking { actions.count() })
        crashOnThread()
        crashOnThread()
        assertEquals(2, crashFiles().size)
        assertEquals(2, runBlocking { actions.count() })
        assertEquals(runBlocking { crash.reporting.localLogs.list().size }, runBlocking { actions.count() })
        runBlocking { actions.clear() }
        assertTrue(crashFiles().isEmpty())
        assertEquals(0, runBlocking { actions.count() })
    }
}
