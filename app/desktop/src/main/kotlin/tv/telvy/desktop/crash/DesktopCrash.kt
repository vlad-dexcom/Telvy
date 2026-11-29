package tv.telvy.desktop.crash

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import tv.telvy.core.crash.DesktopCrashReporting
import tv.telvy.core.crash.LocalCrashLogWriter
import tv.telvy.core.crash.installRedactingUncaughtExceptionHandler
import tv.telvy.core.settings.SettingKey
import tv.telvy.core.settings.Settings
import tv.telvy.core.settings.SettingsEditor
import java.nio.file.Path

/**
 * [Settings] whose target is bound once Koin is up (crash-reporting §3.4). Until then every read suspends, so a
 * crash before Koin hits the handler's 500 ms consent timeout and writes nothing.
 */
internal class DeferredSettings : Settings {
    private val target = CompletableDeferred<Settings>()

    fun bind(settings: Settings) {
        target.complete(settings)
    }

    override fun <T> observe(key: SettingKey<T>): Flow<T> = flow { emitAll(target.await().observe(key)) }

    override suspend fun <T> get(key: SettingKey<T>): T = target.await().get(key)

    override suspend fun <T> set(key: SettingKey<T>, value: T) = target.await().set(key, value)

    override suspend fun reset(key: SettingKey<*>) = target.await().reset(key)

    override suspend fun edit(block: SettingsEditor.() -> Unit) = target.await().edit(block)
}

/** The eagerly created crash reporting (outside Koin) and the settings Koin binds into it later. */
internal class DesktopCrash(val reporting: DesktopCrashReporting, val settings: DeferredSettings)

/** Crash logs in `<logDir>/crashes`, created before anything else in `main()`. */
internal fun createDesktopCrash(
    logDir: Path,
    appVersion: String,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
): DesktopCrash {
    val settings = DeferredSettings()
    val writer = LocalCrashLogWriter(logDir.resolve("crashes"), appVersion)
    return DesktopCrash(DesktopCrashReporting(settings, writer, scope), settings)
}

/**
 * Handler chain, outermost first: DesktopCrashReporting's (writes the log) → redacting handler → whatever was
 * installed before (or stderr). Every handler after the first only sees sanitized throwables.
 */
internal fun DesktopCrash.installHandlers() {
    installRedactingUncaughtExceptionHandler(System.getProperty("user.home"))
    reporting.install()
}
