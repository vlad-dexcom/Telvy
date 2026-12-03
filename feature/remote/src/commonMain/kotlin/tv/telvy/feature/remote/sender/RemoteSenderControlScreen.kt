package tv.telvy.feature.remote.sender

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.safeContentPadding
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.remote_link_back
import tv.telvy.core.resources.remote_sender_back_10
import tv.telvy.core.resources.remote_sender_connect_other
import tv.telvy.core.resources.remote_sender_disconnect
import tv.telvy.core.resources.remote_sender_forget
import tv.telvy.core.resources.remote_sender_forward_10
import tv.telvy.core.resources.remote_sender_link_again
import tv.telvy.core.resources.remote_sender_lost_offline
import tv.telvy.core.resources.remote_sender_lost_revoked
import tv.telvy.core.resources.remote_sender_lost_title
import tv.telvy.core.resources.remote_sender_mute
import tv.telvy.core.resources.remote_sender_next
import tv.telvy.core.resources.remote_sender_no_response
import tv.telvy.core.resources.remote_sender_nothing_playing
import tv.telvy.core.resources.remote_sender_outside_queue
import tv.telvy.core.resources.remote_sender_pause
import tv.telvy.core.resources.remote_sender_play
import tv.telvy.core.resources.remote_sender_previous
import tv.telvy.core.resources.remote_sender_queue_current
import tv.telvy.core.resources.remote_sender_queue_item
import tv.telvy.core.resources.remote_sender_queue_title
import tv.telvy.core.resources.remote_sender_seek
import tv.telvy.core.resources.remote_sender_status_connected
import tv.telvy.core.resources.remote_sender_status_connecting
import tv.telvy.core.resources.remote_sender_status_offline
import tv.telvy.core.resources.remote_sender_status_reconnecting
import tv.telvy.core.resources.remote_sender_status_waiting
import tv.telvy.core.resources.remote_sender_stop
import tv.telvy.core.resources.remote_sender_unmute
import tv.telvy.core.resources.remote_sender_video_on_tv
import tv.telvy.core.resources.remote_sender_volume
import tv.telvy.core.resources.remote_sender_watch_on_phone
import tv.telvy.core.ui.SectionHeader
import tv.telvy.core.ui.TelvyFormat
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.TelvyIconButton
import tv.telvy.core.ui.TelvyImage
import tv.telvy.core.ui.component.TelvyActionRow
import tv.telvy.core.ui.component.TelvyTone
import tv.telvy.data.remote.api.sender.TvPlayState
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private const val ThumbnailAspect = 16f / 9f
private const val MaxVolume = 100

/**
 * Full screen remote (route `RemoteSenderControlRoute`, remote-sender §3.7): TV name and connection status (a polite
 * live region), now playing (the phone's own lookup), a progress bar that moves locally while Playing and seeks on
 * release, −10 / play-pause / +10, previous/next, volume and mute, Stop, Watch on phone, the phone's queue and
 * Disconnect. Every control is disabled (not hidden) unless the TV allowed the phone and is online. `Lost` shows both
 * explanations with Link again ([onConnectOther]) and Forget. The "Watch on phone" sheet and notices are drawn by
 * [RemoteSenderOverlays].
 */
@Composable
public fun RemoteSenderControlScreen(
    viewModel: SenderControlViewModel,
    onBack: () -> Unit,
    onConnectOther: () -> Unit
) {
    val state by viewModel.state.collectAsState()
    val spacing = TelvyTheme.spacing
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(safeContentPadding).padding(spacing.m)
            .testTag(RemoteSenderTags.CONTROL_SCREEN),
        verticalArrangement = Arrangement.spacedBy(spacing.m),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.s)) {
            TelvyIconButton(TelvyIcon.ArrowBack, stringResource(Res.string.remote_link_back), onClick = onBack)
            Column(Modifier.weight(1f)) {
                TelvyText(
                    state.screenName.orEmpty(),
                    style = TelvyTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                statusText(state.status)?.let { status ->
                    TelvyText(
                        stringResource(status),
                        style = TelvyTheme.typography.labelLarge,
                        color = TelvyTheme.colors.onSurfaceMuted,
                        modifier = Modifier.testTag(RemoteSenderTags.STATUS)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        }
        if (state.status == SenderStatus.Lost) {
            Lost(state, viewModel, onConnectOther)
        } else {
            Remote(state, viewModel, onConnectOther)
        }
    }
}

internal fun statusText(status: SenderStatus): StringResource? = when (status) {
    SenderStatus.Idle -> null
    SenderStatus.Connecting -> Res.string.remote_sender_status_connecting
    SenderStatus.WaitingForTv -> Res.string.remote_sender_status_waiting
    SenderStatus.NoResponse -> Res.string.remote_sender_no_response
    SenderStatus.Connected -> Res.string.remote_sender_status_connected
    SenderStatus.Offline, SenderStatus.Lost -> Res.string.remote_sender_status_offline
    SenderStatus.Reconnecting -> Res.string.remote_sender_status_reconnecting
}

@Composable
private fun ColumnScope.Lost(state: SenderControlUiState, viewModel: SenderControlViewModel, onLinkAgain: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().testTag(RemoteSenderTags.LOST),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
    ) {
        TelvyText(
            stringResource(Res.string.remote_sender_lost_title, state.screenName.orEmpty()),
            style = TelvyTheme.typography.titleMedium,
        )
        TelvyText(stringResource(Res.string.remote_sender_lost_offline), style = TelvyTheme.typography.bodyLarge)
        TelvyText(stringResource(Res.string.remote_sender_lost_revoked), style = TelvyTheme.typography.bodyLarge)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s)) {
        TelvyButton(onClick = onLinkAgain, modifier = Modifier.testTag(RemoteSenderTags.LINK_AGAIN)) {
            TelvyText(stringResource(Res.string.remote_sender_link_again))
        }
        if (state.savedScreen != null) {
            TelvyButton(
                onClick = viewModel::forget,
                style = TelvyButtonStyle.Secondary,
                modifier = Modifier.testTag(RemoteSenderTags.FORGET),
            ) { TelvyText(stringResource(Res.string.remote_sender_forget)) }
        }
    }
}

@Suppress("LongMethod")
@Composable
private fun ColumnScope.Remote(
    state: SenderControlUiState,
    viewModel: SenderControlViewModel,
    onConnectOther: () -> Unit,
) {
    val spacing = TelvyTheme.spacing
    val enabled = state.controlsEnabled
    val playback = state.playback
    NowPlaying(state)
    val now = rememberNow(viewModel.clock, playback?.state == TvPlayState.Playing)
    val position = playback?.positionAt(now) ?: Duration.ZERO
    val duration = playback?.duration
    val fraction = if (duration != null && duration > Duration.ZERO) (position / duration).toFloat() else 0f
    SenderSlider(
        fraction = fraction,
        enabled = enabled && duration != null,
        label = stringResource(Res.string.remote_sender_seek),
        onRelease = { value ->
            duration?.let {
                viewModel.seekTo(
                    (it.inWholeMilliseconds * value).toLong().milliseconds
                )
            }
        },
        modifier = Modifier.testTag(RemoteSenderTags.SEEK_BAR),
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TelvyText(TelvyFormat.duration(position), style = TelvyTheme.typography.labelLarge)
        TelvyText(TelvyFormat.duration(duration), style = TelvyTheme.typography.labelLarge)
    }
    Row(
        Modifier.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally),
        horizontalArrangement = Arrangement.spacedBy(spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Control(
            TelvyIcon.SkipPrevious,
            Res.string.remote_sender_previous,
            RemoteSenderTags.PREVIOUS,
            enabled && playback?.hasPrevious == true,
            viewModel::previous
        )
        Control(TelvyIcon.Replay10, Res.string.remote_sender_back_10, RemoteSenderTags.BACK_10, enabled) {
            viewModel.seekBy(-SenderControlViewModel.SeekStep)
        }
        val playing = playback?.state == TvPlayState.Playing
        Control(
            if (playing) TelvyIcon.Pause else TelvyIcon.Play,
            if (playing) Res.string.remote_sender_pause else Res.string.remote_sender_play,
            RemoteSenderTags.PLAY_PAUSE,
            enabled,
            viewModel::playPause,
        )
        Control(TelvyIcon.Forward10, Res.string.remote_sender_forward_10, RemoteSenderTags.FORWARD_10, enabled) {
            viewModel.seekBy(SenderControlViewModel.SeekStep)
        }
        Control(
            TelvyIcon.SkipNext,
            Res.string.remote_sender_next,
            RemoteSenderTags.NEXT,
            enabled && playback?.hasNext == true,
            viewModel::next
        )
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.s)) {
        val muted = playback?.muted == true
        Control(
            if (muted) TelvyIcon.VolumeOff else TelvyIcon.VolumeUp,
            if (muted) Res.string.remote_sender_unmute else Res.string.remote_sender_mute,
            RemoteSenderTags.MUTE,
            enabled,
            viewModel::toggleMute,
        )
        SenderSlider(
            fraction = (playback?.volume ?: 0) / MaxVolume.toFloat(),
            enabled = enabled,
            label = stringResource(Res.string.remote_sender_volume),
            onRelease = { viewModel.setVolume((it * MaxVolume).toInt()) },
            onChange = { viewModel.setVolume((it * MaxVolume).toInt()) },
            modifier = Modifier.weight(1f).testTag(RemoteSenderTags.VOLUME),
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(spacing.s)) {
        TelvyButton(
            onClick = viewModel::stop,
            enabled = enabled,
            style = TelvyButtonStyle.Secondary,
            modifier = Modifier.testTag(RemoteSenderTags.STOP),
        ) {
            TelvyIcon(TelvyIcon.Stop, contentDescription = null)
            TelvyText(stringResource(Res.string.remote_sender_stop))
        }
        TelvyButton(
            onClick = viewModel::requestWatchOnPhone,
            enabled = state.canWatchOnPhone,
            modifier = Modifier.testTag(RemoteSenderTags.WATCH_ON_PHONE),
        ) { TelvyText(stringResource(Res.string.remote_sender_watch_on_phone)) }
    }
    Queue(state, viewModel)
    TelvyActionRow(
        label = stringResource(Res.string.remote_sender_connect_other),
        onClick = onConnectOther,
        modifier = Modifier.testTag(RemoteSenderTags.CONNECT_OTHER),
        leading = { TelvyIcon(TelvyIcon.Cast, contentDescription = null) },
    )
    TelvyActionRow(
        label = stringResource(Res.string.remote_sender_disconnect),
        onClick = viewModel::disconnect,
        tone = TelvyTone.Error,
        modifier = Modifier.testTag(RemoteSenderTags.DISCONNECT),
    )
}

@Composable
private fun NowPlaying(state: SenderControlUiState) {
    val video = state.nowPlaying
    Column(
        Modifier.fillMaxWidth().testTag(RemoteSenderTags.NOW_PLAYING),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
    ) {
        if (video == null) {
            TelvyText(
                stringResource(Res.string.remote_sender_nothing_playing),
                style = TelvyTheme.typography.titleMedium
            )
            return@Column
        }
        if (video.thumbnails.isNotEmpty()) {
            TelvyImage(
                thumbnails = video.thumbnails,
                contentDescription = null,
                modifier = Modifier.fillMaxWidth().aspectRatio(ThumbnailAspect),
                shape = TelvyTheme.shapes.medium,
            )
        }
        if (state.outsideQueue) {
            TelvyText(
                stringResource(Res.string.remote_sender_outside_queue),
                style = TelvyTheme.typography.labelLarge,
                color = TelvyTheme.colors.onSurfaceMuted,
            )
        }
        TelvyText(
            video.title ?: stringResource(Res.string.remote_sender_video_on_tv),
            style = TelvyTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag(RemoteSenderTags.TITLE),
        )
        video.channel?.let { TelvyText(it, style = TelvyTheme.typography.bodyMedium) }
    }
}

@Composable
private fun Queue(state: SenderControlUiState, viewModel: SenderControlViewModel) {
    val queue = state.queue ?: return
    if (queue.videoIds.isEmpty()) return
    SectionHeader(stringResource(Res.string.remote_sender_queue_title))
    val currentId = state.playback?.videoId
    queue.videoIds.forEachIndexed { index, id ->
        val title = state.queueTitles[id] ?: stringResource(Res.string.remote_sender_queue_item, index + 1)
        val current = index == queue.currentIndex && (currentId == null || currentId == id)
        TelvyActionRow(
            label = title,
            description = if (current) stringResource(Res.string.remote_sender_queue_current, title) else null,
            onClick = { viewModel.playQueueItem(index) },
            enabled = state.controlsEnabled,
            selected = current,
            modifier = Modifier.testTag(RemoteSenderTags.queueItem(index)),
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun Control(icon: TelvyIcon, label: StringResource, tag: String, enabled: Boolean, onClick: () -> Unit) {
    TelvyIconButton(
        icon,
        stringResource(label),
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.testTag(tag),
    )
}
