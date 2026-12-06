package tv.telvy.app

import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.data.remote.AndroidMulticastLock
import tv.telvy.data.remote.LanDiscovery
import tv.telvy.data.remote.RemoteDiscovery
import tv.telvy.data.remote.RemotePlatform
import tv.telvy.data.remote.androidNetworkChanges
import tv.telvy.data.remote.api.AppVisibility
import tv.telvy.data.remote.sender.DialDiscovery
import tv.telvy.data.remote.sender.SenderDiscovery

/** remote-control §7 decision 1: Android TV (the `DeviceType.Tv` rule) is a receiver; phones and tablets are not. */
public fun Context.isRemoteControlReceiver(): Boolean = isTelevision()

/** Android TV: DIAL with the Wi-Fi multicast lock and network callback; foreground from ProcessLifecycleOwner. */
internal actual fun remotePlatformModule(): Module = module {
    single { RemotePlatform(isReceiver = true, screenName = RemotePlatform.ANDROID_TV) }
    single<RemoteDiscovery> {
        val context = androidContext()
        LanDiscovery(
            dispatchers = get(),
            osName = "Android",
            networkChanges = androidNetworkChanges(context),
            multicastLock = AndroidMulticastLock(context),
        )
    }
    includes(appVisibilityModule)
    single { RemoteReceiver(discoverySupported = true) }
}

/**
 * Phones and tablets (remote-sender §3.9): DIAL discovery client with the network callback; same visibility.
 * PR-S3 (§3.13): the background service starter and the notification permission gate.
 */
internal actual fun senderPlatformModule(): Module = module {
    includes(appVisibilityModule)
    single<SenderDiscovery> {
        DialDiscovery(dispatchers = get(), networkChanges = androidNetworkChanges(androidContext()))
    }
    single {
        val dispatchers = get<DispatcherProvider>()
        val scope = get<CoroutineScope>(AppScope)
        AndroidSenderBackground(
            context = androidContext(),
            serviceState = get(),
            // Not debounced: a start is allowed only while an activity is really started.
            activityStarted = ProcessLifecycleOwner.get().lifecycle.startedChanges().flowOn(dispatchers.main)
                .stateIn(scope, SharingStarted.Eagerly, false),
            scope = scope,
        )
    }
    single<SenderBackground> { get<AndroidSenderBackground>() }
    single<NotificationPermissionGate> {
        val koin = getKoin()
        AndroidNotificationPermissionGate(androidContext(), get(), onResult = {
            koin.get<AndroidSenderBackground>().onPermissionResult()
        })
    }
}

/** Foreground from ProcessLifecycleOwner (10 s stop debounce), shared by the receiver and the sender. */
private val appVisibilityModule: Module = module {
    single<AppVisibility> {
        val dispatchers = get<DispatcherProvider>()
        val lifecycle = ProcessLifecycleOwner.get().lifecycle
        DebouncedAppVisibility(
            started = lifecycle.startedChanges().flowOn(dispatchers.main),
            scope = get<CoroutineScope>(AppScope),
            initial = false,
        )
    }
}

/** ON_START → true, ON_STOP → false; observed on the main thread (the flow is collected there). */
internal fun Lifecycle.startedChanges(): Flow<Boolean> = callbackFlow {
    val observer = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            trySend(true)
        }

        override fun onStop(owner: LifecycleOwner) {
            trySend(false)
        }
    }
    trySend(currentState.isAtLeast(Lifecycle.State.STARTED))
    addObserver(observer)
    awaitClose { removeObserver(observer) }
}
