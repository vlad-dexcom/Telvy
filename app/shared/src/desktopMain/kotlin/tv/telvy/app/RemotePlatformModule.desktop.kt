package tv.telvy.app

import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.data.remote.LanDiscovery
import tv.telvy.data.remote.RemoteDiscovery
import tv.telvy.data.remote.RemotePlatform
import tv.telvy.data.remote.api.AppVisibility

/** Desktop is a receiver; DIAL discovery on macOS and Linux only (§3.6, §7 decision 13). */
internal actual fun remotePlatformModule(): Module = module {
    val os = System.getProperty("os.name").orEmpty()
    single { RemotePlatform(isReceiver = true, screenName = RemotePlatform.desktopScreenName(os)) }
    single<RemoteDiscovery> { LanDiscovery(dispatchers = get(), osName = os) }
    single<AppVisibility> { AlwaysForeground }
    single { RemoteReceiver(discoverySupported = !os.startsWith("Windows", ignoreCase = true)) }
}
