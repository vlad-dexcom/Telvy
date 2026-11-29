package tv.telvy

import kotlinx.coroutines.CoroutineScope
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.dsl.binds
import org.koin.dsl.module
import tv.telvy.app.AppScope
import tv.telvy.app.Distribution
import tv.telvy.core.crash.CrashReporter
import tv.telvy.core.crash.CrashReporting
import tv.telvy.crash.CrashlyticsCrashReporting
import tv.telvy.crash.firebaseCrashlyticsFacade
import tv.telvy.data.updater.updaterModule

/**
 * Binds AppInfo with Distribution.Full, the self-updater ([updaterModule], updater spec §6) and Crashlytics (one
 * CrashlyticsCrashReporting as CrashReporting and CrashReporter; capability Unavailable when built without
 * google-services.json). `foss` gets no-op alternatives where an interface must be satisfied.
 */
internal val flavorModule: Module = module {
    includes(appInfoModule(Distribution.Full), updaterModule)
    single {
        CrashlyticsCrashReporting(
            facade = firebaseCrashlyticsFacade(androidContext()),
            settings = get(),
            scope = get<CoroutineScope>(AppScope),
            distribution = Distribution.Full,
        )
    } binds arrayOf(CrashReporting::class, CrashReporter::class)
}
