package tv.telvy.data.updater

import org.koin.core.module.Module

/** Platform bindings of [UpdateService]; included only by the `full` flavor and Desktop. */
public expect val updaterModule: Module
