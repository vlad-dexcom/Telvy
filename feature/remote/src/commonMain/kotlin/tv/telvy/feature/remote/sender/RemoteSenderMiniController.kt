package tv.telvy.feature.remote.sender

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.ElevationLevel
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.telvyElevation
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.remote_sender_add_to_queue
import tv.telvy.core.resources.remote_sender_button_connected
import tv.telvy.core.resources.remote_sender_button_idle
import tv.telvy.core.resources.remote_sender_cancel
import tv.telvy.core.resources.remote_sender_connect_other
import tv.telvy.core.resources.remote_sender_disconnect
import tv.telvy.core.resources.remote_sender_mini_open
import tv.telvy.core.resources.remote_sender_more
import tv.telvy.core.resources.remote_sender_nothing_playing
import tv.telvy.core.resources.remote_sender_notice_added
import tv.telvy.core.resources.remote_sender_notice_pause_failed
import tv.telvy.core.resources.remote_sender_notice_send_failed
import tv.telvy.core.resources.remote_sender_notice_stop_failed
import tv.telvy.core.resources.remote_sender_pause
import tv.telvy.core.resources.remote_sender_play
import tv.telvy.core.resources.remote_sender_play_from
import tv.telvy.core.resources.remote_sender_play_from_start
import tv.telvy.core.resources.remote_sender_play_on_tv
import tv.telvy.core.resources.remote_sender_take_back_pause
import tv.telvy.core.resources.remote_sender_take_back_stop
import tv.telvy.core.resources.remote_sender_video_on_tv
import tv.telvy.core.resources.remote_sender_watch_on_phone
import tv.telvy.core.ui.TelvyFormat
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.TelvyIconButton
import tv.telvy.core.ui.TelvyImage
import tv.telvy.core.ui.component.ItemMenu
import tv.telvy.core.ui.component.ItemMenuAction
import tv.telvy.core.ui.component.TelvyNotice
import tv.telvy.core.ui.component.TelvySheet
import tv.telvy.core.ui.component.TelvyTone
import tv.telvy.data.remote.api.sender.SenderState
import tv.telvy.data.remote.api.sender.TvAfterTakeBack
import tv.telvy.data.remote.api.sender.TvPlayState
import kotlin.time.Duration

/** Height of the mini-controller (§3.7); `:app:shared` reserves it in the safe content padding. */
public val RemoteSenderMiniControllerHeight: Dp = 64.dp

private const val ThumbnailAspect = 16f / 9f
private const val NoticeMillis = 4_000L

/**
 * Mini-controller (remote-sender §3.7), placed by `:app:shared` above the phone bottom bar on top-level destinations
 * while a TV is connected: thumbnail, title, play/pause and an overflow (Watch on phone, Connect to another TV,
 * Disconnect, drawn by [RemoteSenderOverlays]); a tap elsewhere opens the remote screen ([onOpen]). Nothing while
 * Idle.
 */
@Suppress("LongMethod")
@Composable
public fun RemoteSenderMiniController(
    viewModel: SenderControlViewModel,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    if (!state.hasTv) return
    val spacing = TelvyTheme.spacing
    val openLabel = stringResource(Res.string.remote_sender_mini_open)
    Row(
        modifier
            .fillMaxWidth()
            .height(RemoteSenderMiniControllerHeight)
            .telvyElevation(ElevationLevel.Level2, TelvyTheme.shapes.medium)
            .clickable(role = Role.Button, onClick = onOpen)
            .semantics { contentDescription = openLabel }
            .padding(horizontal = spacing.s)
            .testTag(RemoteSenderTags.MINI),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.s),
    ) {
        val video = state.nowPlaying
        if (video != null && video.thumbnails.isNotEmpty()) {
            TelvyImage(
                video.thumbnails,
                contentDescription = null,
                modifier = Modifier.fillMaxHeight().padding(vertical = spacing.s).aspectRatio(ThumbnailAspect),
                shape = TelvyTheme.shapes.small,
            )
        }
        Column(Modifier.weight(1f)) {
            TelvyText(
                when {
                    video == null -> stringResource(Res.string.remote_sender_nothing_playing)
                    else -> video.title ?: stringResource(Res.string.remote_sender_video_on_tv)
                },
                style = TelvyTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val subtitle = statusText(state.status)?.let { stringResource(it) }
            TelvyText(
                listOfNotNull(state.screenName, subtitle).joinToString(" · "),
                style = TelvyTheme.typography.labelMedium,
                color = TelvyTheme.colors.onSurfaceMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val playing = state.playback?.state == TvPlayState.Playing
        TelvyIconButton(
            if (playing) TelvyIcon.Pause else TelvyIcon.Play,
            stringResource(if (playing) Res.string.remote_sender_pause else Res.string.remote_sender_play),
            onClick = viewModel::playPause,
            enabled = state.controlsEnabled,
            modifier = Modifier.testTag(RemoteSenderTags.MINI_PLAY_PAUSE),
        )
        TelvyIconButton(
            TelvyIcon.MoreVert,
            stringResource(Res.string.remote_sender_more),
            onClick = viewModel::openMenu,
            modifier = Modifier.testTag(RemoteSenderTags.MINI_MORE),
        )
    }
}

/**
 * Cast icon button (§3.7, §3.8): "Connect to TV" while not connected, "Connected to ‹name›" (filled icon) while
 * connected.
 */
@Composable
public fun RemoteSenderButton(state: SenderState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val connected = state as? SenderState.Connected
    TelvyIconButton(
        if (connected != null) TelvyIcon.CastConnected else TelvyIcon.Cast,
        if (connected != null) {
            stringResource(Res.string.remote_sender_button_connected, connected.screen.name)
        } else {
            stringResource(Res.string.remote_sender_button_idle)
        },
        onClick = onClick,
        modifier = modifier.testTag(RemoteSenderTags.BUTTON),
    )
}

/**
 * The full-window layers of the sender UI, placed once by `:app:shared` over its content: the "Watch on phone" sheet
 * (§3.12: titled with the looked-up title, **Stop on TV** first with default focus, **Leave TV paused**, Cancel), the
 * mini-controller's overflow menu (AC-S52) and the transient notices. [onOpenPlayer] runs only after the user chose
 * in the sheet; the video is the one whose title the sheet showed (AC-S51).
 */
@Suppress("LongMethod") // Three layers: menu, sheet, notice.
@Composable
public fun BoxScope.RemoteSenderOverlays(
    viewModel: SenderControlViewModel,
    onOpenPlayer: (TakeBackOpen) -> Unit,
    onConnectOther: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    val menuOpen by viewModel.menuOpen.collectAsState()
    val notice by viewModel.notice.collectAsState()
    val open by rememberUpdatedState(onOpenPlayer)
    // Outlives the sheet, which closes before takeBack returns.
    val scope = rememberCoroutineScope()
    if (menuOpen && state.hasTv) {
        val actions = buildList {
            if (state.canWatchOnPhone) {
                add(
                    ItemMenuAction(
                        stringResource(Res.string.remote_sender_watch_on_phone)
                    ) { viewModel.requestWatchOnPhone() }
                )
            }
            add(
                ItemMenuAction(
                    stringResource(Res.string.remote_sender_connect_other),
                    TelvyIcon.Cast,
                    onClick = onConnectOther
                )
            )
            add(ItemMenuAction(stringResource(Res.string.remote_sender_disconnect), onClick = viewModel::disconnect))
        }
        ItemMenu(title = state.screenName.orEmpty(), actions = actions, onDismissRequest = viewModel::closeMenu)
    }
    state.takeBackSheet?.let { sheet ->
        val first = remember { FocusRequester() }
        TelvySheet(
            title = sheet.video.title ?: stringResource(Res.string.remote_sender_video_on_tv),
            defaultFocus = first,
            onDismissRequest = viewModel::dismissWatchOnPhone,
            modifier = Modifier.testTag(RemoteSenderTags.TAKE_BACK_SHEET),
        ) {
            SheetAction(
                stringResource(Res.string.remote_sender_take_back_stop),
                RemoteSenderTags.TAKE_BACK_STOP,
                Modifier.focusRequester(first),
            ) { scope.launch { viewModel.watchOnPhone(TvAfterTakeBack.Stop)?.let(open) } }
            SheetAction(stringResource(Res.string.remote_sender_take_back_pause), RemoteSenderTags.TAKE_BACK_PAUSE) {
                scope.launch { viewModel.watchOnPhone(TvAfterTakeBack.LeavePaused)?.let(open) }
            }
            SheetAction(
                stringResource(Res.string.remote_sender_cancel),
                RemoteSenderTags.TAKE_BACK_CANCEL,
                onClick = viewModel::dismissWatchOnPhone,
            )
        }
    }
    notice?.let { current ->
        LaunchedEffect(current) {
            delay(NoticeMillis)
            viewModel.clearNotice()
        }
        TelvyNotice(
            stringResource(
                when (current) {
                    SenderNotice.StopFailed -> Res.string.remote_sender_notice_stop_failed
                    SenderNotice.PauseFailed -> Res.string.remote_sender_notice_pause_failed
                    SenderNotice.AddedToQueue -> Res.string.remote_sender_notice_added
                    SenderNotice.SendFailed -> Res.string.remote_sender_notice_send_failed
                    SenderNotice.NothingPlaying -> Res.string.remote_sender_nothing_playing
                },
            ),
            modifier = Modifier.align(
                Alignment.TopCenter
            ).padding(TelvyTheme.spacing.l).testTag(RemoteSenderTags.NOTICE),
            tone = if (current == SenderNotice.AddedToQueue) TelvyTone.Info else TelvyTone.Warning,
            liveRegion = true,
        )
    }
}

/**
 * The player's "Play on TV" sheet (§3.8): **Play on TV from ‹position›** (default focus), **Play on TV from the
 * start**, **Add to TV queue**.
 */
@Composable
public fun BoxScope.PlayOnTvSheet(
    position: Duration,
    onPlayFromPosition: () -> Unit,
    onPlayFromStart: () -> Unit,
    onAddToQueue: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    val first = remember { FocusRequester() }
    val title = stringResource(Res.string.remote_sender_play_on_tv)
    TelvySheet(
        title = title,
        defaultFocus = first,
        onDismissRequest = onDismissRequest,
        modifier = Modifier.testTag(RemoteSenderTags.PLAY_SHEET),
    ) {
        SheetAction(
            stringResource(Res.string.remote_sender_play_from, TelvyFormat.duration(position)),
            RemoteSenderTags.PLAY_FROM_POSITION,
            Modifier.focusRequester(first),
        ) {
            onDismissRequest()
            onPlayFromPosition()
        }
        SheetAction(stringResource(Res.string.remote_sender_play_from_start), RemoteSenderTags.PLAY_FROM_START) {
            onDismissRequest()
            onPlayFromStart()
        }
        SheetAction(stringResource(Res.string.remote_sender_add_to_queue), RemoteSenderTags.ADD_TO_QUEUE) {
            onDismissRequest()
            onAddToQueue()
        }
    }
}

@Composable
private fun SheetAction(label: String, tag: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth()) {
        TelvyButton(
            onClick = onClick,
            style = TelvyButtonStyle.Secondary,
            modifier = modifier.fillMaxWidth().testTag(tag),
        ) { TelvyText(label) }
    }
}
