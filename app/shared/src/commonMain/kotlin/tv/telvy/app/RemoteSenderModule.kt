package tv.telvy.app

import io.ktor.client.HttpClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import org.koin.core.module.Module
import org.koin.core.qualifier.Qualifier
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.dsl.onClose
import tv.telvy.core.network.NetworkConfig
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.remote.api.AppVisibility
import tv.telvy.data.remote.api.sender.RemoteSender
import tv.telvy.data.remote.api.sender.SenderKeepAlive
import tv.telvy.data.remote.createLoungeHttpClient
import tv.telvy.data.remote.sender.DefaultRemoteSender
import tv.telvy.data.remote.sender.SenderDiscovery

/** The sender's own Lounge client (remote-sender §3.9): HTTPS-only, host guard, no GoogleAuth, no cookies. */
public val LoungeSenderHttpClient: Qualifier = named("loungeSender")

/** Before PR-S3 only a started activity keeps the sender's bind session alive (§3.3 Lifecycle). */
internal class VisibilityKeepAlive(visibility: AppVisibility) : SenderKeepAlive {
    override val active: StateFlow<Boolean> = visibility.isForeground
}

/** Account switches on the phone (remote-sender §3.5): the phone's queue belongs to the account that sent it. */
internal fun accountSwitches(auth: AuthRepository): Flow<Unit> =
    auth.activeAccount.map { it?.id }.distinctUntilChanged().drop(1).map { }

/**
 * remote-sender §3.9: loaded by the Android app on phones and tablets only (`!isRemoteControlReceiver()`), never
 * together with `remoteModule` and never on TV or Desktop. Nothing is created at Koin start.
 */
public val remoteSenderModule: Module = module {
    includes(senderPlatformModule())
    single<HttpClient>(LoungeSenderHttpClient) { createLoungeHttpClient(get<NetworkConfig>()) } onClose { it?.close() }
    single<SenderKeepAlive> { VisibilityKeepAlive(get()) }
    single {
        DefaultRemoteSender(
            secureStorage = get(),
            keepAlive = get(),
            httpClient = get(LoungeSenderHttpClient),
            discovery = get<SenderDiscovery>(),
            dispatchers = get(),
            clock = get(),
            resets = accountSwitches(get()),
        )
    } onClose { it?.close() }
    single<RemoteSender> { get<DefaultRemoteSender>() }
}

/** [SenderDiscovery] and [AppVisibility] of the platform. */
internal expect fun senderPlatformModule(): Module
