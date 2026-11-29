package tv.telvy.crash

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tv.telvy.app.Distribution
import tv.telvy.core.crash.CrashKey
import tv.telvy.core.crash.CrashReporter
import tv.telvy.core.crash.CrashReporting
import tv.telvy.core.crash.CrashReportingCapability
import tv.telvy.core.crash.CrashSanitizer
import tv.telvy.core.crash.LocalCrashLogs
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.Settings

/**
 * CrashReporting + CrashReporter for `full`; observes AppSettings.CrashReportingEnabled in the app scope and
 * reconciles Crashlytics with it on [reconcileDispatcher] (never the main thread: Crashlytics touches disk).
 */
internal class CrashlyticsCrashReporting(
    private val facade: CrashlyticsFacade?,
    private val settings: Settings,
    scope: CoroutineScope,
    private val distribution: Distribution,
    private val reconcileDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : CrashReporting, CrashReporter {
    override val capability: CrashReportingCapability =
        if (facade == null) CrashReportingCapability.Unavailable else CrashReportingCapability.RemoteOptIn

    override val enabled: Flow<Boolean> = settings.observe(AppSettings.CrashReportingEnabled)

    override val localLogs: LocalCrashLogs? = null

    private val mutex = Mutex()

    /** What Crashlytics was last set to; null until the first reconciliation (so a start always re-applies). */
    private var applied: Boolean? = null

    /** Gate for recordNonFatal/setKey: true only between a completed opt-in and the next opt-out. */
    @Volatile
    private var consented: Boolean = false

    init {
        if (facade != null) {
            scope.launch(reconcileDispatcher) {
                // An unreadable store leaves Crashlytics as the manifest set it: collection off.
                enabled.catch { }.collect { reconcile(it) }
            }
        }
    }

    /**
     * Opt-out is applied to Crashlytics before it is persisted (Crashlytics keeps its own flag, so a crash in between
     * must not leave cached reports to be sent); opt-in is persisted first, then applied.
     */
    override suspend fun setEnabled(enabled: Boolean) {
        if (facade == null) return
        if (enabled) {
            settings.set(AppSettings.CrashReportingEnabled, true)
            withContext(reconcileDispatcher) { reconcile(true) }
        } else {
            withContext(reconcileDispatcher) { reconcile(false) }
            settings.set(AppSettings.CrashReportingEnabled, false)
        }
    }

    override fun recordNonFatal(throwable: Throwable) {
        if (facade == null || !consented) return
        facade.recordException(CrashSanitizer.sanitize(throwable))
    }

    override fun setKey(key: CrashKey, value: String) {
        val accepted = key.accept(value)
        if (facade != null && consented && accepted != null) facade.setCustomKey(key.wireName, accepted)
    }

    /** false: disable, then delete; true: delete pre-consent caches, then enable (crash-reporting §3.3). */
    private suspend fun reconcile(enabled: Boolean) {
        val crashlytics = facade ?: return
        mutex.withLock {
            if (applied == enabled) return
            if (enabled) {
                crashlytics.deleteUnsentReports()
                crashlytics.setCollectionEnabled(true)
                consented = true
                setKey(CrashKey.Distribution, distribution.name)
            } else {
                consented = false
                crashlytics.setCollectionEnabled(false)
                crashlytics.deleteUnsentReports()
            }
            applied = enabled
        }
    }
}
