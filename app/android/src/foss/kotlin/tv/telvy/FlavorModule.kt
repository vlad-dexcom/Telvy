package tv.telvy

import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.app.Distribution
import tv.telvy.core.crash.CrashReporter
import tv.telvy.core.crash.CrashReporting
import tv.telvy.core.crash.NoCrashReporting
import tv.telvy.core.crash.NoOpCrashReporter
import tv.telvy.data.updater.UpdateService

/**
 * Binds AppInfo with Distribution.Foss. updater and crash-reporting add their full-only bindings to the `full`
 * flavor module; `foss` gets no-op alternatives where an interface must be satisfied: no self-updater
 * ([UpdateService.Disabled], updater AC-28) and no crash reporting (NoCrashReporting/NoOpCrashReporter,
 * crash-reporting AC-10).
 */
internal val flavorModule: Module = module {
    includes(appInfoModule(Distribution.Foss))
    single<UpdateService> { UpdateService.Disabled }
    single<CrashReporting> { NoCrashReporting }
    single<CrashReporter> { NoOpCrashReporter }
}
