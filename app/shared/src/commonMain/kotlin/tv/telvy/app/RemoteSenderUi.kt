package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.koin.mp.KoinPlatform
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.RemoteSenderConnectRoute
import tv.telvy.core.navigation.RemoteSenderControlRoute
import tv.telvy.core.navigation.replacePlayer
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.remote_sender_add_to_queue
import tv.telvy.core.resources.remote_sender_play_on_tv
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.component.ItemMenuAction
import tv.telvy.core.ui.component.NoVideoMenuActions
import tv.telvy.data.remote.api.sender.RemoteSender
import tv.telvy.data.remote.api.sender.SenderCommand
import tv.telvy.feature.player.CastContext
import tv.telvy.feature.remote.sender.LinkedTvsSettingsContent
import tv.telvy.feature.remote.sender.PlayOnTvSheet
import tv.telvy.feature.remote.sender.RemoteSenderButton
import tv.telvy.feature.remote.sender.RemoteSenderConnectScreen
import tv.telvy.feature.remote.sender.RemoteSenderControlScreen
import tv.telvy.feature.remote.sender.RemoteSenderOverlays
import tv.telvy.feature.remote.sender.SenderConnectViewModel
import tv.telvy.feature.remote.sender.SenderControlViewModel
import tv.telvy.feature.remote.sender.SenderSettingsViewModel
import tv.telvy.feature.settings.SettingsViewModel
import kotlin.time.Duration

/**
 * The phone's sender UI of this window (remote-sender §3.7–§3.9): the shared remote view model, the player's
 * "Play on TV" sheet request and the action to run after Connect to TV succeeded. Null (no
 * [LocalSenderUi]) on TV and Desktop, where `remoteSenderModule` is never loaded.
 */
internal class SenderUi(val control: SenderControlViewModel, val scope: CoroutineScope) {
    /** The player's cast button asked for the "Play on TV" sheet; the context is read when the sheet opens. */
    var playRequest: PlayRequest? by mutableStateOf(null)

    /** Runs once Connect to TV reached `Active` (the cast button / Video screen started the connection). */
    var afterConnect: (() -> Unit)? = null

    /** The TV allowed the phone and is online: sending is possible now. */
    val active: Boolean get() = control.state.value.controlsEnabled

    /** Sends [command] and opens the remote screen when the TV got it (else the "Couldn't send" notice). */
    fun playOnTv(navController: NavController, command: SenderCommand.PlayQueue, before: () -> Unit = {}) {
        scope.launch {
            if (control.playOnTv(command)) {
                before()
                navController.navigate(RemoteSenderControlRoute) { launchSingleTop = true }
            }
        }
    }

    /** [action] now when connected, else after the user connected on the Connect screen. */
    fun whenConnected(navController: NavController, action: () -> Unit) {
        if (active) {
            action()
        } else {
            afterConnect = action
            navController.navigate(RemoteSenderConnectRoute) { launchSingleTop = true }
        }
    }
}

internal class PlayRequest(val context: () -> CastContext, val onPlayed: () -> Unit)

internal val LocalSenderUi: ProvidableCompositionLocal<SenderUi?> = staticCompositionLocalOf { null }

/**
 * The window's [SenderUi] on phones where `remoteSenderModule` is loaded; null elsewhere and until the sender was
 * created (off the main thread; creating it starts nothing on the network).
 */
@Suppress("ReturnCount") // Each early return is one platform/creation case.
@Composable
internal fun rememberSenderUi(deviceType: DeviceType): SenderUi? {
    if (deviceType != DeviceType.Phone) return null
    val koin = remember { KoinPlatform.getKoin() }
    if (remember(koin) { koin.getOrNull<SenderPresence>() } == null) return null
    val sender by produceState<RemoteSender?>(null, koin) {
        value = withContext(Dispatchers.Default) { koin.get<RemoteSender>() }
    }
    if (sender == null) return null
    val control = koinViewModel<SenderControlViewModel>()
    val scope = rememberCoroutineScope()
    return remember(control, scope) { SenderUi(control, scope) }
}

/** The routes `RemoteSenderConnectRoute` and `RemoteSenderControlRoute` (no arguments, no deep links, §3.9). */
internal fun NavGraphBuilder.remoteSenderDestinations(navController: NavController) {
    composable<RemoteSenderConnectRoute> {
        val ui = LocalSenderUi.current ?: return@composable
        RemoteSenderConnectScreen(
            viewModel = koinViewModel<SenderConnectViewModel>(),
            onConnected = {
                val next = ui.afterConnect
                ui.afterConnect = null
                if (next != null) {
                    navController.popBackStack()
                    next()
                } else {
                    navController.navigate(RemoteSenderControlRoute) {
                        popUpTo<RemoteSenderConnectRoute> { inclusive = true }
                        launchSingleTop = true
                    }
                }
            },
            onBack = {
                ui.afterConnect = null
                navController.popBackStack()
            },
        )
    }
    composable<RemoteSenderControlRoute> {
        val ui = LocalSenderUi.current ?: return@composable
        RemoteSenderControlScreen(
            viewModel = ui.control,
            onBack = { navController.popBackStack() },
            onConnectOther = { navController.navigate(RemoteSenderConnectRoute) { launchSingleTop = true } },
        )
    }
}

/**
 * The sender's full-window layers (phones): the Watch-on-phone sheet, the mini-controller menu, notices and the
 * player's "Play on TV" sheet. "Watch on phone" opens the player with `replacePlayer` (one PlayerRoute, §3.12).
 */
@Composable
internal fun SenderOverlays(navController: NavController) {
    val ui = LocalSenderUi.current ?: return
    SenderOpenRequestsEffect(ui, navController)
    Box(Modifier.fillMaxSize()) {
        SenderNotificationPrompt(ui)
        RemoteSenderOverlays(
            viewModel = ui.control,
            onOpenPlayer = { open ->
                navController.replacePlayer(
                    PlayerRoute(
                        videoId = open.videoId.value,
                        playlistId = open.playlistId?.value,
                        startPositionMs = open.start.inWholeMilliseconds,
                    ),
                )
            },
            onConnectOther = {
                ui.control.closeMenu()
                navController.navigate(RemoteSenderConnectRoute) { launchSingleTop = true }
            },
        )
        ui.playRequest?.let { request ->
            val context = remember(request) { request.context() }
            PlayOnTvSheet(
                position = context.position,
                onPlayFromPosition = {
                    ui.playOnTv(
                        navController,
                        context.toCommand(context.position),
                        request.onPlayed
                    )
                },
                onPlayFromStart = { ui.playOnTv(navController, context.toCommand(Duration.ZERO), request.onPlayed) },
                onAddToQueue = { ui.scope.launch { ui.control.addToQueue(context.videoId) } },
                onDismissRequest = { ui.playRequest = null },
            )
        }
    }
}

private fun CastContext.toCommand(start: Duration): SenderCommand.PlayQueue =
    SenderCommand.PlayQueue(playlistVideoIds, currentIndex, playlistId, start.coerceAtLeast(Duration.ZERO))

/**
 * The player's cast slot (§3.8): connected and `Active` → the "Play on TV" sheet; else Connect to TV first, then the
 * sheet. "Play on TV" pauses the local player ([pause]; Back returns to it) and opens the remote screen.
 */
internal fun senderCastButton(
    ui: SenderUi?,
    navController: NavController,
    pause: () -> Unit,
): (@Composable (() -> CastContext) -> Unit)? = ui?.let {
    {
            context ->
        val state by ui.control.state.collectAsState()
        RemoteSenderButton(state.sender, onClick = {
            ui.whenConnected(navController) { ui.playRequest = PlayRequest(context, onPlayed = pause) }
        })
    }
}

/** The Video screen's "Play on TV" (§3.8): `PlayQueue` of one video from 0 (after Connect when needed). */
internal fun senderPlayVideo(ui: SenderUi?, navController: NavController): ((VideoId) -> Unit)? = ui?.let {
    {
            id ->
        ui.whenConnected(navController) {
            ui.playOnTv(navController, SenderCommand.PlayQueue(listOf(id), 0, null, Duration.ZERO))
        }
    }
}

/** Video card menu entries (§3.8): "Play on TV" and "Add to TV queue", only while a TV is connected and `Active`. */
@Suppress("ReturnCount")
@Composable
internal fun senderMenuActions(navController: NavController): (Video) -> List<ItemMenuAction> {
    val ui = LocalSenderUi.current ?: return NoVideoMenuActions
    val active by ui.control.activeState()
    if (!active) return NoVideoMenuActions
    val play = stringResource(Res.string.remote_sender_play_on_tv)
    val queue = stringResource(Res.string.remote_sender_add_to_queue)
    return remember(ui, navController, play, queue) {
        {
                video ->
            listOf(
                ItemMenuAction(play, TelvyIcon.Cast) {
                    ui.control.remember(video)
                    ui.playOnTv(navController, SenderCommand.PlayQueue(listOf(video.id), 0, null, Duration.ZERO))
                },
                ItemMenuAction(queue, TelvyIcon.PlaylistPlay) {
                    ui.control.remember(video)
                    ui.scope.launch { ui.control.addToQueue(video.id) }
                },
            )
        }
    }
}

@Composable
private fun SenderControlViewModel.activeState(): State<Boolean> {
    val state = state.collectAsState()
    return remember(state) { androidx.compose.runtime.derivedStateOf { state.value.controlsEnabled } }
}

/** Settings "Linked TVs" (§3.11), phones only; Forget all asks `Confirmation.ForgetAllTvs` first. */
@Composable
internal fun linkedTvsSection(settings: SettingsViewModel, navController: NavController): (@Composable () -> Unit)? {
    LocalSenderUi.current ?: return null
    return remember(settings, navController) {
        {
            LinkedTvsSettingsContent(
                viewModel = koinViewModel<SenderSettingsViewModel>(),
                onConnectToTv = { navController.navigate(RemoteSenderConnectRoute) { launchSingleTop = true } },
                onForgetAll = settings::requestForgetAllTvs,
                notificationsDenied = remember { KoinPlatform.getKoin().getOrNull<NotificationPermissionGate>() }
                    ?.denied() == true,
            )
        }
    }
}
