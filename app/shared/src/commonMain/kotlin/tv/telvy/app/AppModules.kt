package tv.telvy.app

import app.cash.sqldelight.db.SqlDriver
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okio.Path
import org.koin.core.module.Module
import org.koin.core.qualifier.Qualifier
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.dsl.onClose
import tv.telvy.core.common.DefaultDispatcherProvider
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.database.DatabaseDriverFactory
import tv.telvy.core.database.TelvyDatabase
import tv.telvy.core.database.createDatabase
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.core.settings.DataStoreSettings
import tv.telvy.core.settings.Settings
import tv.telvy.core.settings.createSettingsDataStore
import kotlin.time.Clock

/** App identity, provided by the platform/flavor module. */
public enum class Distribution { Full, Foss, Desktop }

public data class AppInfo(
    val versionName: String,
    val distribution: Distribution,
    val isDebug: Boolean,
)

/** Location of the non-secret settings DataStore file (core-modules §3.5). */
public data class SettingsPath(val path: Path)

/** Qualifier of the app-wide [CoroutineScope]; public so flavor modules (crash reporting) can use the app scope. */
public val AppScope: Qualifier = named("app")

/** Owns the SQL driver so that closing Koin closes it; [database] is what the app injects. */
internal class DatabaseHandle(private val driver: SqlDriver) : AutoCloseable {
    val database: TelvyDatabase = createDatabase(driver)

    var isClosed: Boolean = false
        private set

    override fun close() {
        driver.close()
        isClosed = true
    }
}

/**
 * Platform-independent definitions (all `single`, lazy, none createdAtStart):
 * DispatcherProvider → DefaultDispatcherProvider; kotlin.time.Clock → Clock.System;
 * NetworkConfig (userAgent "Telvy/<versionName>"); HttpClient → createHttpClient(get()) with onClose { close() };
 * Settings → DataStoreSettings(createSettingsDataStore(get<SettingsPath>().path, appScope));
 * TelvyDatabase → createDatabase(get<DatabaseDriverFactory>().create()) with onClose closing the driver;
 * CoroutineScope (named "app") → SupervisorJob + Dispatchers.Default, cancelled onClose.
 */
public val coreModule: Module = module {
    single<DispatcherProvider> { DefaultDispatcherProvider }
    single<Clock> { Clock.System }
    single { NetworkConfig(userAgent = "Telvy/${get<AppInfo>().versionName}") }
    single<HttpClient> { createHttpClient(get<NetworkConfig>()) } onClose { it?.close() }
    single<CoroutineScope>(AppScope) { CoroutineScope(SupervisorJob() + Dispatchers.Default) } onClose { it?.cancel() }
    single<Settings> {
        DataStoreSettings(createSettingsDataStore(get<SettingsPath>().path, get<CoroutineScope>(AppScope)))
    }
    single { DatabaseHandle(get<DatabaseDriverFactory>().create()) } onClose { it?.close() }
    single<TelvyDatabase> { get<DatabaseHandle>().database }
}

/**
 * Platform bindings: SecureStorage → PlatformSecureStorage, DatabaseDriverFactory, SettingsPath; Android also the
 * ContentLocale (Desktop: bound by the app, from the locale main() recorded before applying the app language).
 */
public expect fun platformModule(): Module

/** The platform `PlayerEngine` (features-public §3.10): Media3 on Android, mpv on Desktop, else Unavailable. */
internal expect fun playerEngineModule(): Module

/**
 * Everything the app needs, in override-safe order. [extra] lets an app module add flavor/test modules last; it must
 * bind `UpdateService` (the updater implementation or `UpdateService.Disabled`).
 */
public fun appModules(vararg extra: Module): List<Module> =
    listOf(
        platformModule(),
        coreModule,
        authModule,
        libraryModule,
        updateUiModule,
        youtubeModule,
        playerEngineModule(),
        featuresModule,
        thirdPartyModule,
        settingsModule,
    ) + extra

/**
 * Applies process-wide settings before Koin starts: Log.minLevel = Debug if [isDebug] else Warn (core-modules §3.1).
 */
public fun configureLogging(isDebug: Boolean) {
    Log.minLevel = if (isDebug) LogLevel.Debug else LogLevel.Warn
}
