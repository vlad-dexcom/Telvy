package tv.telvy

import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.app.Distribution
import tv.telvy.data.updater.UpdateService

/**
 * Binds AppInfo with Distribution.Foss. updater and crash-reporting add their full-only bindings to the `full`
 * flavor module; `foss` gets no-op alternatives where an interface must be satisfied: no self-updater
 * ([UpdateService.Disabled], updater AC-28).
 */
internal val flavorModule: Module = module {
    includes(appInfoModule(Distribution.Foss))
    single<UpdateService> { UpdateService.Disabled }
}
