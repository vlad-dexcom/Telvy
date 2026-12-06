package tv.telvy.app

import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.Qualifier
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.dsl.onClose
import tv.telvy.core.network.NetworkConfig
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.remote.api.sender.RemoteSender
import tv.telvy.data.remote.api.sender.SenderKeepAlive
import tv.telvy.data.remote.createLoungeHttpClient
import tv.telvy.data.remote.sender.DefaultRemoteSender
import tv.telvy.data.remote.sender.SenderDiscovery
import tv.telvy.feature.remote.sender.SenderConnectViewModel
import tv.telvy.feature.remote.sender.SenderControlViewModel
import tv.telvy.feature.remote.sender.SenderSettingsViewModel
import tv.telvy.feature.remote.sender.SenderVideoLookup
import tv.telvy.feature.settings.LinkedTvsForgetter

/** The sender's own Lounge client (remote-sender §3.9): HTTPS-only, host guard, no GoogleAuth, no cookies. */
public val LoungeSenderHttpClient: Qualifier = named("loungeSender")

/**
 * remote-sender §3.13 (PR-S3): the platform's background control. Android: starts `RemoteSenderService` when the
 * sender becomes `Connected(Active)` while an activity is started. Not bound on Desktop (and never on TV, which has
 * no sender).
 */
internal fun interface SenderBackground {
    fun attach(sender: RemoteSender)
}

/** Account switches on the phone (remote-sender §3.5): the phone's queue belongs to the account that sent it. */
internal fun accountSwitches(auth: AuthRepository): Flow<Unit> =
    auth.activeAccount.map { it?.id }.distinctUntilChanged().drop(1).map { }

/**
 * Account switches (remote-sender §3.5): reset the sender's queue and the remote screen's title cache (titles were
 * looked up with the previous account).
 */
internal val SenderAccountSwitches: Qualifier = named("senderAccountSwitches")

/** Bound only with [remoteSenderModule]: the app shows the sender UI (phones) where it exists. */
internal object SenderPresence

/**
 * remote-sender §3.7–§3.11: the phone UI's view models and Settings hook. Needs a [RemoteSender] binding (the real
 * one in [remoteSenderModule], a fake in tests).
 */
internal val remoteSenderUiModule: Module = module {
    single { SenderPresence }
    viewModel { SenderConnectViewModel(get(), DefaultRemoteSender.ANDROID_SENDER_NAME) }
    // PR-S3: one lookup for the remote screen and the background notification (§3.5, §3.13).
    single {
        SenderVideoLookup(
            sender = get(),
            source = get(),
            clock = get(),
            titleResets = getOrNull<Flow<Unit>>(SenderAccountSwitches) ?: emptyFlow(),
        ).also { lookup -> get<CoroutineScope>(AppScope).launch { lookup.run() } }
    }
    viewModel { SenderControlViewModel(get(), get<SenderVideoLookup>(), get()) }
    viewModel { SenderSettingsViewModel(get()) }
    single<LinkedTvsForgetter> {
        val koin = getKoin()
        LinkedTvsForgetter {
            val sender = koin.get<RemoteSender>()
            sender.savedScreens.value.forEach { sender.forget(it.id) }
        }
    }
}

/**
 * remote-sender §3.9: loaded by the Android app on phones and tablets only (`!isRemoteControlReceiver()`), never
 * together with `remoteModule` and never on TV or Desktop. Nothing is created at Koin start.
 */
public val remoteSenderModule: Module = module {
    includes(senderPlatformModule(), remoteSenderUiModule)
    single<Flow<Unit>>(SenderAccountSwitches) { accountSwitches(get()) }
    single<HttpClient>(LoungeSenderHttpClient) { createLoungeHttpClient(get<NetworkConfig>()) } onClose { it?.close() }
    single { SenderServiceState() }
    single { SenderOpenRequests() }
    single<SenderKeepAlive> { ServiceAwareKeepAlive(get(), get(), get(AppScope)) }
    single {
        DefaultRemoteSender(
            secureStorage = get(),
            keepAlive = get(),
            httpClient = get(LoungeSenderHttpClient),
            discovery = get<SenderDiscovery>(),
            dispatchers = get(),
            clock = get(),
            resets = get<Flow<Unit>>(SenderAccountSwitches),
        )
    } onClose { it?.close() }
    single<RemoteSender> {
        get<DefaultRemoteSender>().also { sender -> getOrNull<SenderBackground>()?.attach(sender) }
    }
}

/** [SenderDiscovery], `AppVisibility` and (Android) [SenderBackground] of the platform. */
internal expect fun senderPlatformModule(): Module
