package tv.telvy.core.crash

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.Settings
import java.lang.Thread.UncaughtExceptionHandler
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** Desktop implementation of CrashReporting + CrashReporter (capability LocalLogs). */
public class DesktopCrashReporting internal constructor(
    private val settings: Settings,
    private val writer: LocalCrashLogWriter,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
) : CrashReporting, CrashReporter {
    /** Non-fatal writes and [localLogs] file access run on `Dispatchers.IO`. */
    @Suppress("InjectDispatcher") // The public constructor is fixed by the spec; tests use the internal one.
    public constructor(settings: Settings, writer: LocalCrashLogWriter, scope: CoroutineScope) :
        this(settings, writer, scope, Dispatchers.IO)

    /** Last consent observed from [settings]; null until the first value is known. */
    @Volatile
    private var consent: Boolean? = null

    /** How long the crash handler waits for an unknown consent value (crash-reporting §3.4). */
    internal var consentTimeout: Duration = 500.milliseconds

    override val capability: CrashReportingCapability = CrashReportingCapability.LocalLogs

    override val enabled: Flow<Boolean> = settings.observe(AppSettings.LocalCrashLogsEnabled)

    override val localLogs: LocalCrashLogs = FileCrashLogs(writer.directory, ioDispatcher = ioDispatcher)

    init {
        scope.launch {
            // A failing settings store leaves consent unknown: the handler then reads it with a timeout.
            enabled.catch { }.collect { consent = it }
        }
    }

    override suspend fun setEnabled(enabled: Boolean) {
        settings.set(AppSettings.LocalCrashLogsEnabled, enabled)
        consent = enabled
    }

    override fun recordNonFatal(throwable: Throwable) {
        val thread = Thread.currentThread()
        val sanitized = CrashSanitizer.sanitize(throwable, System.getProperty("user.home"))
        scope.launch(ioDispatcher) {
            if (consentNow()) writer.write(thread, sanitized, fatal = false)
        }
    }

    /** The Desktop log format has no key section: values are validated (AC-4) and not stored. */
    override fun setKey(key: CrashKey, value: String) {
        key.accept(value)
    }

    /** Installs the default uncaught-exception handler (chaining the previous one); idempotent. */
    public fun install() {
        synchronized(HandlerLock) {
            val current = Thread.getDefaultUncaughtExceptionHandler()
            if (current is Handler) return
            Thread.setDefaultUncaughtExceptionHandler(Handler(current))
        }
    }

    /** Known consent, or a blocking read limited to [consentTimeout]; false if it fails or times out. */
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun consentNow(): Boolean = consent ?: try {
        runBlocking { withTimeoutOrNull(consentTimeout) { settings.get(AppSettings.LocalCrashLogsEnabled) } } ?: false
    } catch (e: Throwable) {
        false
    }

    /** Writes the log (if consented), then passes a sanitized copy to [previous] (or prints it). */
    internal inner class Handler(internal val previous: UncaughtExceptionHandler?) : UncaughtExceptionHandler {
        @Suppress("TooGenericExceptionCaught", "SwallowedException")
        override fun uncaughtException(thread: Thread, throwable: Throwable) {
            val home = System.getProperty("user.home")
            try {
                if (consentNow()) writer.write(thread, throwable, fatal = true)
            } catch (e: Throwable) {
                // The previous handler must still run.
            }
            val sanitized = CrashSanitizer.sanitize(throwable, home)
            if (previous != null) {
                previous.uncaughtException(thread, sanitized)
            } else {
                printUncaught(thread, sanitized, home)
            }
        }
    }
}
