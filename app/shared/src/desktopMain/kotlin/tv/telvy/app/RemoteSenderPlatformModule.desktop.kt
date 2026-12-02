package tv.telvy.app

import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.data.remote.api.AppVisibility
import tv.telvy.data.remote.sender.DialDiscovery
import tv.telvy.data.remote.sender.SenderDiscovery

/** Desktop is not a sender in this task (remote-sender §7 decision 2); this keeps the module complete for later. */
internal actual fun senderPlatformModule(): Module = module {
    single<SenderDiscovery> { DialDiscovery(dispatchers = get()) }
    single<AppVisibility> { AlwaysForeground }
}
