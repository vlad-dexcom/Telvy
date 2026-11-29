package tv.telvy

import android.app.Application
import org.junit.runner.RunWith
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.Thread.UncaughtExceptionHandler
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/** crash-reporting AC-10 / AC-3: startup installs the redacting handler before Koin, wrapping Crashlytics'. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class StartupOrderTest {
    private var original: UncaughtExceptionHandler? = null
    private val received = mutableListOf<Throwable>()

    /** Stand-in for the handler FirebaseInitProvider (Crashlytics) installs before Application.onCreate. */
    private val crashlyticsHandler = UncaughtExceptionHandler { _, e -> received += e }

    @BeforeTest
    fun setUp() {
        original = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(crashlyticsHandler)
    }

    @AfterTest
    fun tearDown() {
        stopKoin()
        Thread.setDefaultUncaughtExceptionHandler(original)
    }

    @Test
    fun ac10RedactingHandlerIsInstalledBeforeKoinAndWrapsCrashlytics() {
        var handlerWhenKoinStarted: UncaughtExceptionHandler? = null
        val probe = module {
            single(createdAtStart = true) {
                Probe().also { handlerWhenKoinStarted = Thread.getDefaultUncaughtExceptionHandler() }
            }
        }

        startTelvy(RuntimeEnvironment.getApplication(), flavorModule, probe)

        val installed = Thread.getDefaultUncaughtExceptionHandler()!!
        assertNotSame(crashlyticsHandler, installed)
        assertEquals(installed, handlerWhenKoinStarted)

        // Chain order: redacting handler → Crashlytics' handler, which receives the sanitized copy.
        installed.uncaughtException(Thread.currentThread(), IllegalStateException("GET /x?access_token=abc"))
        val throwable = received.single()
        assertFalse("abc" in throwable.message!!)
        assertTrue(throwable.message!!.startsWith("java.lang.IllegalStateException: "))
    }

    private class Probe
}
