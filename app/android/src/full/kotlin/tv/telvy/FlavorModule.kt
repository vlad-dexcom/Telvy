package tv.telvy

import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.app.Distribution

/**
 * Binds AppInfo with Distribution.Full. updater and crash-reporting add their full-only bindings to the `full`
 * flavor module; `foss` gets no-op alternatives where an interface must be satisfied.
 */
internal val flavorModule: Module = module {
    includes(appInfoModule(Distribution.Full))
}
