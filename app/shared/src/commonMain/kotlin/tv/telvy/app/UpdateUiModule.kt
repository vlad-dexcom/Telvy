package tv.telvy.app

import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import tv.telvy.feature.update.UpdateViewModel

/**
 * Update UI bindings (updater spec §6). `UpdateService` itself is bound by the app modules: the updater for `full`
 * and Desktop, `UpdateService.Disabled` for `foss`.
 */
internal val updateUiModule: Module = module {
    viewModel { UpdateViewModel(get()) }
}
