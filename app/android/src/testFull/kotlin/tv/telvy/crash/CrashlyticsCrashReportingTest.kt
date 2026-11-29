package tv.telvy.crash

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.FakeSettings
import tv.telvy.app.Distribution
import tv.telvy.core.crash.CrashKey
import tv.telvy.core.crash.CrashReportingCapability
import tv.telvy.core.settings.AppSettings
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class CrashlyticsCrashReportingTest {
    /** Records every facade call in order (with the calling thread). */
    private class FakeFacade : CrashlyticsFacade {
        val calls = CopyOnWriteArrayList<String>()
        val recorded = CopyOnWriteArrayList<Throwable>()
        val threads = CopyOnWriteArrayList<Thread>()

        private fun call(name: String) {
            calls += name
            threads += Thread.currentThread()
        }

        override fun setCollectionEnabled(enabled: Boolean) = call("setCollectionEnabled($enabled)")

        override fun deleteUnsentReports() = call("deleteUnsentReports")

        override fun recordException(throwable: Throwable) {
            call("recordException")
            recorded += throwable
        }

        override fun setCustomKey(key: String, value: String) = call("setCustomKey($key=$value)")
    }

    private val facade = FakeFacade()

    private fun TestScope.reporting(
        settings: FakeSettings,
        facade: CrashlyticsFacade? = this@CrashlyticsCrashReportingTest.facade,
    ) =
        CrashlyticsCrashReporting(
            facade = facade,
            settings = settings,
            scope = backgroundScope,
            distribution = Distribution.Full,
            reconcileDispatcher = StandardTestDispatcher(testScheduler),
        )

    /** AC-5: default settings → disable then delete at start; non-fatals and keys never reach the facade. */
    @Test
    fun ac5DefaultIsOffAndDropsEverything() = runTest {
        val crash = reporting(FakeSettings())
        runCurrent()
        assertEquals(CrashReportingCapability.RemoteOptIn, crash.capability)
        assertEquals(listOf("setCollectionEnabled(false)", "deleteUnsentReports"), facade.calls)

        crash.recordNonFatal(IllegalStateException("x"))
        crash.setKey(CrashKey.TopLevelScreen, "Home")
        runCurrent()
        assertEquals(listOf("setCollectionEnabled(false)", "deleteUnsentReports"), facade.calls)
    }

    /** AC-6: setEnabled(true) persists, deletes before enabling, then non-fatals pass sanitized. */
    @Test
    fun ac6OptInDeletesBeforeEnablingAndSanitizes() = runTest {
        val settings = FakeSettings()
        val crash = reporting(settings)
        runCurrent()
        facade.calls.clear()

        crash.setEnabled(true)
        runCurrent()
        assertEquals(true, settings.values.value[AppSettings.CrashReportingEnabled.name])
        assertEquals(
            listOf("deleteUnsentReports", "setCollectionEnabled(true)", "setCustomKey(distribution=Full)"),
            facade.calls,
        )

        crash.recordNonFatal(IOException("GET /x?access_token=abc for bob@example.com"))
        val recorded = facade.recorded.single()
        assertEquals("java.io.IOException: GET /x?access_token=[REDACTED] for [EMAIL]", recorded.message)
    }

    /** AC-4 (Android): only allow-listed CrashKey values reach setCustomKey after opt-in. */
    @Test
    fun ac4KeysAreValidated() = runTest {
        val crash = reporting(FakeSettings(mapOf(AppSettings.CrashReportingEnabled.name to true)))
        runCurrent()
        facade.calls.clear()
        crash.setKey(CrashKey.TopLevelScreen, "Search")
        crash.setKey(CrashKey.TopLevelScreen, "dQw4w9WgXcQ")
        crash.setKey(CrashKey.PlayerEngine, "user@example.com")
        assertEquals(listOf("setCustomKey(screen=Search)"), facade.calls)
    }

    /** AC-7 (review): opt-out reaches Crashlytics before `false` is persisted. */
    @Test
    fun ac7OptOutIsAppliedBeforeItIsPersisted() = runTest {
        val settings = FakeSettings(mapOf(AppSettings.CrashReportingEnabled.name to true))
        val persistedAtCall = mutableListOf<Any?>()
        val recording = object : CrashlyticsFacade by facade {
            override fun setCollectionEnabled(enabled: Boolean) {
                persistedAtCall += settings.values.value[AppSettings.CrashReportingEnabled.name]
                facade.setCollectionEnabled(enabled)
            }
        }
        val crash = reporting(settings, recording)
        runCurrent()
        persistedAtCall.clear()

        crash.setEnabled(false)
        runCurrent()
        assertEquals(listOf<Any?>(true), persistedAtCall)
        assertEquals(false, settings.values.value[AppSettings.CrashReportingEnabled.name])
    }

    /** AC-7: opt-out disables then deletes, drops later non-fatals; a persisted false is re-applied on start. */
    @Test
    fun ac7OptOutAndReapplyOnStart() = runTest {
        val settings = FakeSettings(mapOf(AppSettings.CrashReportingEnabled.name to true))
        val crash = reporting(settings)
        runCurrent()
        facade.calls.clear()

        crash.setEnabled(false)
        runCurrent()
        assertEquals(listOf("setCollectionEnabled(false)", "deleteUnsentReports"), facade.calls)
        crash.recordNonFatal(IllegalStateException("x"))
        assertTrue(facade.recorded.isEmpty())

        // Next start: the facade was left enabled by someone else; the persisted false wins.
        val leftEnabled = FakeFacade().apply { setCollectionEnabled(true) }
        leftEnabled.calls.clear()
        reporting(settings, leftEnabled)
        runCurrent()
        assertEquals(listOf("setCollectionEnabled(false)", "deleteUnsentReports"), leftEnabled.calls)
    }

    /** AC-8: without Firebase (null facade) the capability is Unavailable and setEnabled is a no-op. */
    @Test
    fun ac8NullFacadeIsUnavailable() = runTest {
        val settings = FakeSettings()
        val crash = reporting(settings, facade = null)
        assertEquals(CrashReportingCapability.Unavailable, crash.capability)
        crash.setEnabled(true)
        crash.recordNonFatal(IllegalStateException("x"))
        crash.setKey(CrashKey.Distribution, "Full")
        runCurrent()
        assertTrue(AppSettings.CrashReportingEnabled.name !in settings.values.value)
    }

    /** Reviewer note: reconciliation (disk I/O in Crashlytics) runs off the calling/main thread by default. */
    @Test
    fun ac5ReconciliationRunsOffTheCallingThread() {
        @Suppress("InjectDispatcher")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val crash = CrashlyticsCrashReporting(facade, FakeSettings(), scope, Distribution.Full)
            val startupCalls = listOf("setCollectionEnabled(false)", "deleteUnsentReports")
            val deadline = System.currentTimeMillis() + TIMEOUT_MS
            while (facade.calls.size < startupCalls.size && System.currentTimeMillis() < deadline) Thread.sleep(POLL_MS)
            runBlocking { crash.setEnabled(true) }
            val optInCalls = listOf("deleteUnsentReports", "setCollectionEnabled(true)")
            assertEquals(startupCalls + optInCalls, facade.calls.filterNot { it.startsWith("setCustomKey") })
            facade.threads.forEach { assertNotEquals(Thread.currentThread(), it) }
            assertFalse(facade.threads.any { it.name.startsWith("Test worker") })
        } finally {
            scope.cancel()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
        const val POLL_MS = 10L
    }
}
