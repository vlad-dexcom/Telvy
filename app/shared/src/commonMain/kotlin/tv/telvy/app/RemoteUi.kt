package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation.NavController
import kotlinx.coroutines.withContext
import org.koin.mp.KoinPlatform
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.remote.api.RemoteControl
import tv.telvy.feature.remote.RemoteConnectionNotice
import tv.telvy.feature.remote.RemotePairingPrompt
import kotlin.time.Clock

/**
 * [RemoteControl] on receivers, null elsewhere (and until resolved). Resolved off the main thread: creating it builds
 * the Lounge HttpClient (remote-control §3.9).
 */
@Composable
internal fun rememberRemoteControl(): RemoteControl? {
    val koin = KoinPlatform.getKoin()
    val remote by produceState<RemoteControl?>(null, koin) {
        if (koin.getOrNull<RemoteReceiver>() == null) return@produceState
        value = withContext(koin.get<DispatcherProvider>().io) { koin.get<RemoteControl>() }
    }
    return remote
}

/**
 * remote-control §3.9: on receivers, the pairing prompt and the connection notice above the NavHost, and the
 * [RemoteControlCoordinator] for [navController]. Nothing on phones.
 */
@Composable
internal fun RemoteOverlays(navController: NavController) {
    val remote = rememberRemoteControl() ?: return
    val koin = KoinPlatform.getKoin()
    LaunchedEffect(remote, navController) {
        val dispatchers = koin.get<DispatcherProvider>()
        val coordinator = RemoteControlCoordinator(
            hub = koin.get(),
            backupFlow = koin.get<SettingsBackupFlow>().active,
            clock = koin.get<Clock>(),
            // The account is resolved only for a held command; the repository exists by then (SignIn is on top).
            activeAccount = { withContext(dispatchers.io) { koin.get<AuthRepository>() }.activeAccount.value?.id },
        )
        coordinator.run(navController)
    }
    Box(Modifier.fillMaxSize()) {
        RemoteConnectionNotice(
            remote,
            Modifier.align(Alignment.BottomStart).padding(TelvyTheme.spacing.l),
        )
        RemotePairingPrompt(remote)
    }
}
