package tv.telvy.app

import io.ktor.client.HttpClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.Qualifier
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.dsl.onClose
import tv.telvy.core.model.VideoId
import tv.telvy.core.network.NetworkConfig
import tv.telvy.data.remote.DefaultRemoteControl
import tv.telvy.data.remote.DefaultRemotePlaybackHub
import tv.telvy.data.remote.RemoteDiscovery
import tv.telvy.data.remote.RemotePlatform
import tv.telvy.data.remote.api.AppVisibility
import tv.telvy.data.remote.api.RemoteCommand
import tv.telvy.data.remote.api.RemoteControl
import tv.telvy.data.remote.api.RemotePlaybackHub
import tv.telvy.data.remote.api.RemotePlaybackTarget
import tv.telvy.data.remote.api.RemoteQueue
import tv.telvy.data.remote.createLoungeHttpClient
import tv.telvy.feature.remote.RemoteSettingsViewModel
import tv.telvy.feature.settings.RemotePairingResetter

/** The Lounge client (remote-control §3.9): HTTPS-only, `www.youtube.com` host guard, no GoogleAuth, no cookies. */
public val LoungeHttpClient: Qualifier = named("lounge")

/** Platform facts for the Settings section: no DIAL discovery switch on Windows (§3.6). */
internal class RemoteReceiver(val discoverySupported: Boolean)

/**
 * The [RemotePlaybackHub] the app hands to players and the coordinator: it forwards everything to [delegate] (whose
 * registered target the Lounge status reporter reads) and remembers the registered player for the
 * [RemoteControlCoordinator].
 */
internal class AppRemotePlaybackHub(private val delegate: RemotePlaybackHub) : RemotePlaybackHub {
    private val current = MutableStateFlow<RemotePlaybackTarget?>(null)

    /** The player on screen, or null (§3.7: commands for it are then dropped). */
    val target: StateFlow<RemotePlaybackTarget?> = current.asStateFlow()

    override val commands: SharedFlow<RemoteCommand> get() = delegate.commands
    override val queue: StateFlow<RemoteQueue?> get() = delegate.queue

    override fun moveTo(videoId: VideoId) {
        delegate.moveTo(videoId)
    }

    override fun register(target: RemotePlaybackTarget): RemotePlaybackHub.Registration {
        val inner = delegate.register(target)
        current.value = target
        return RemotePlaybackHub.Registration {
            inner.close()
            current.compareAndSet(target, null)
        }
    }
}

/**
 * remote-control §3.9: loaded only on receivers (Android TV, Desktop) — the Android app adds it on TV only, so on
 * phones [RemotePlaybackHub] is not bound and `PlayerViewModel` gets null. Nothing here is created at Koin start;
 * [TelvyApp] resolves [RemoteControl] off the main thread on its first composition.
 */
public val remoteModule: Module = module {
    includes(remotePlatformModule())
    single { DefaultRemotePlaybackHub() }
    single { AppRemotePlaybackHub(get<DefaultRemotePlaybackHub>()) }
    single { SettingsBackupFlow() }
    single<RemotePlaybackHub> { get<AppRemotePlaybackHub>() }
    single<HttpClient>(LoungeHttpClient) { createLoungeHttpClient(get<NetworkConfig>()) } onClose { it?.close() }
    single {
        DefaultRemoteControl(
            settings = get(),
            secureStorage = get(),
            visibility = get<AppVisibility>(),
            hub = get(),
            httpClient = get(LoungeHttpClient),
            discovery = get<RemoteDiscovery>(),
            platform = get<RemotePlatform>(),
            dispatchers = get(),
            clock = get(),
        )
    } onClose { it?.close() }
    single<RemoteControl> { get<DefaultRemoteControl>() }
    single<RemotePairingResetter> {
        val koin = getKoin()
        RemotePairingResetter { koin.get<RemoteControl>().resetPairing() }
    }
    viewModel { RemoteSettingsViewModel(get(), get(), get(), get<RemoteReceiver>().discoverySupported) }
}

/** [RemotePlatform], [RemoteDiscovery], [AppVisibility] and [RemoteReceiver] of the platform (§3.9). */
internal expect fun remotePlatformModule(): Module
