package tv.telvy.core.crash

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import tv.telvy.core.settings.AppSettings
import java.awt.EventQueue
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
import kotlin.test.fail

@Suppress("TooManyFunctions")
class DesktopCrashReportingTest {
    private val root: Path = Files.createTempDirectory("telvy-crash")
    private val dir: Path = root.resolve("crashes")

    @Suppress("InjectDispatcher")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val home = System.getProperty("user.home")
    private var original: UncaughtExceptionHandler? = null

    /** What the handler that was installed before Telvy's received, and how many log files existed at that time. */
    private val received = CopyOnWriteArrayList<Pair<Throwable, Int>>()
    private val previous = UncaughtExceptionHandler { _, e -> received += e to crashFiles().size }

    @BeforeTest
    fun setUp() {
        original = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(previous)
    }

    @AfterTest
    fun tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(original)
        scope.cancel()
        root.toFile().deleteRecursively()
    }

    private fun crashFiles(): List<Path> =
        if (Files.exists(dir)) dir.listDirectoryEntries("crash-*.log") else emptyList()

    private fun reporting(settings: FakeSettings = FakeSettings()) =
        DesktopCrashReporting(settings, LocalCrashLogWriter(dir, "1.0"), scope)

    private fun awaitReceived(count: Int) {
        val deadline = System.currentTimeMillis() + 10_000
        while (received.size < count) {
            if (System.currentTimeMillis() > deadline) fail("previous handler not called")
            Thread.sleep(10)
        }
    }

    private fun secretMessage() = "GET https://x/?access_token=SECRETTOKEN from $home/Movies"

    private fun assertSanitizedLog(file: Path) {
        val text = file.readText()
        assertFalse("SECRETTOKEN" in text)
        assertFalse(home in text)
        assertFalse(System.getProperty("user.name") in text)
        System.getenv().values.filter { it.length >= 16 }
            .forEach { assertFalse(it in text, "environment value leaked") }
        assertTrue(text.startsWith("Telvy 1.0 (Desktop)\nTime: "))
        assertTrue("access_token=[REDACTED] from ~/Movies" in text)
    }

    /** AC-11: an uncaught exception on a background thread writes one sanitized file; previous handler still runs. */
    @Test
    fun ac11BackgroundThreadCrashWritesOneFile() {
        reporting().install()
        Thread({ throw IllegalStateException(secretMessage()) }, "worker").apply {
            start()
            join()
        }

        awaitReceived(1)
        assertSanitizedLog(crashFiles().single())
        assertTrue("Thread: worker\nFatal: true" in crashFiles().single().readText())
        assertFalse("SECRETTOKEN" in received.single().first.message!!)
    }

    /** AC-11: an exception on the AWT event thread reaches the default handler and is logged. */
    @Test
    fun ac11AwtEventThreadCrashWritesOneFile() {
        reporting().install()
        EventQueue.invokeLater { throw IllegalArgumentException(secretMessage()) }

        awaitReceived(1)
        assertSanitizedLog(crashFiles().single())
    }

    /** AC-11: with consent off nothing is written, and the previous handler is still called. */
    @Test
    fun ac11ConsentOffWritesNothing() {
        val crash = reporting(FakeSettings(mapOf(AppSettings.LocalCrashLogsEnabled.name to false)))
        crash.install()
        Thread { throw IllegalStateException("x") }.apply {
            start()
            join()
        }

        awaitReceived(1)
        assertEquals(emptyList(), crashFiles())
    }

    /** AC-11: if consent cannot be read within 500 ms, nothing is written and the chain continues. */
    @Test
    fun ac11UnreadableConsentTimesOut() {
        reporting(FakeSettings(hang = true)).install()
        val start = System.nanoTime()
        Thread { throw IllegalStateException("x") }.apply {
            start()
            join()
        }
        val elapsedMs = (System.nanoTime() - start) / 1_000_000

        awaitReceived(1)
        assertTrue(elapsedMs in 450..5_000, "elapsed $elapsedMs ms")
        assertEquals(emptyList(), crashFiles())
    }

    /** AC-11: setEnabled persists consent and applies it to non-fatals immediately. */
    @Test
    fun ac11NonFatalsFollowConsent() = runBlocking {
        val settings = FakeSettings()
        val crash = reporting(settings)
        assertEquals(CrashReportingCapability.LocalLogs, crash.capability)
        assertTrue(crash.enabled.first())

        crash.setEnabled(false)
        assertEquals(false, settings.values.value[AppSettings.LocalCrashLogsEnabled.name])
        crash.recordNonFatal(IllegalStateException("dropped"))
        Thread.sleep(300)
        assertEquals(emptyList(), crashFiles())

        crash.setEnabled(true)
        crash.recordNonFatal(IllegalStateException(secretMessage()))
        val deadline = System.currentTimeMillis() + 10_000
        while (crashFiles().isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertSanitizedLog(crashFiles().single())
        assertTrue("Fatal: false" in crashFiles().single().readText())
    }

    /**
     * AC-3/AC-11 (handler chain order, as app:desktop installs it): Telvy's log handler → redacting handler →
     * previously installed handler. The file exists before the previous handler runs, which gets a sanitized copy.
     */
    @Test
    fun ac11HandlerChainOrder() {
        installRedactingUncaughtExceptionHandler(home)
        val crash = reporting()
        crash.install()
        crash.install()

        val outer = assertIs<DesktopCrashReporting.Handler>(Thread.getDefaultUncaughtExceptionHandler())
        val redacting = assertIs<RedactingUncaughtExceptionHandler>(outer.previous)
        assertSame(previous, redacting.previous)

        Thread { throw IllegalStateException(secretMessage()) }.apply {
            start()
            join()
        }
        awaitReceived(1)
        val (throwable, filesAtThatTime) = received.single()
        assertEquals(1, filesAtThatTime)
        assertEquals(
            "java.lang.IllegalStateException: GET https://x/?access_token=[REDACTED] from ~/Movies",
            throwable.message,
        )
    }
}
