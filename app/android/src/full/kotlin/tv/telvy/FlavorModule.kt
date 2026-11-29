package tv.telvy

import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.app.Distribution
import tv.telvy.data.updater.updaterModule

/**
 * Binds AppInfo with Distribution.Full and the self-updater ([updaterModule], updater spec §6). crash-reporting adds
 * its full-only bindings here; `foss` gets no-op alternatives where an interface must be satisfied.
 */
internal val flavorModule: Module = module {
    includes(appInfoModule(Distribution.Full), updaterModule)
}
