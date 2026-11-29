package tv.telvy.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.time.Duration
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.model.VideoId
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_back
import tv.telvy.core.resources.action_cancel
import tv.telvy.core.resources.action_retry
import tv.telvy.core.resources.error_player_unavailable
import tv.telvy.core.resources.player_details
import tv.telvy.core.resources.player_forward
import tv.telvy.core.resources.player_fullscreen
import tv.telvy.core.resources.player_fullscreen_exit
import tv.telvy.core.resources.player_menu_subtitles
import tv.telvy.core.resources.player_next
import tv.telvy.core.resources.player_pause
import tv.telvy.core.resources.player_pip
import tv.telvy.core.resources.player_play
import tv.telvy.core.resources.player_play_now
import tv.telvy.core.resources.player_replay
import tv.telvy.core.resources.player_resumed_at
import tv.telvy.core.resources.player_seek_bar
import tv.telvy.core.resources.player_settings
import tv.telvy.core.resources.player_skip_segment
import tv.telvy.core.resources.player_skipped
import tv.telvy.core.resources.player_start_over
import tv.telvy.core.resources.player_time
import tv.telvy.core.resources.player_up_next
import tv.telvy.core.resources.player_up_next_countdown
import tv.telvy.core.resources.segment_filler
import tv.telvy.core.resources.segment_interaction
import tv.telvy.core.resources.segment_intro
import tv.telvy.core.resources.segment_music_offtopic
import tv.telvy.core.resources.segment_outro
import tv.telvy.core.resources.segment_preview
import tv.telvy.core.resources.segment_self_promo
import tv.telvy.core.resources.segment_sponsor
import tv.telvy.core.resources.video_live_badge
import tv.telvy.core.ui.TelvyFormat
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.isRetryable
import tv.telvy.core.ui.localizedMessage
import tv.telvy.player.api.PlaybackStatus

@Suppress("LongParameterList", "LongMethod")
@Composable
internal fun BoxScope.Overlay(
    state: PlayerUiState,
    actions: PlayerActions,
    playPauseFocus: FocusRequester,
    onOpenChannel: (ChannelId) -> Unit,
    onOpenDetails: ((VideoId) -> Unit)?,
    pictureInPicture: PictureInPictureControl?,
    fullscreen: FullscreenControl?,
    isFullscreen: Boolean,
) {
    val vm = actions.viewModel
    val padding = LocalAdaptiveInfo.current.contentPadding
    val spacing = TelvyTheme.spacing
    Column(
        modifier = Modifier.align(Alignment.TopStart).fillMaxWidth()
            .background(Color.Black.copy(alpha = ScrimAlpha)).padding(padding).padding(spacing.m)
            .testTag(PlayerTags.OVERLAY_TOP),
        verticalArrangement = Arrangement.spacedBy(spacing.s),
    ) {
        state.title?.let { OverlayTitle(state.videoId, it) }
        state.channel?.let { channel ->
            TelvyButton(
                onClick = actions.withActivity { onOpenChannel(channel.id) },
                style = TelvyButtonStyle.Secondary,
                modifier = Modifier.testTag(PlayerTags.CHANNEL),
            ) { TelvyText(channel.name, style = TelvyTheme.typography.labelLarge) }
        }
    }
    Column(
        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .background(Color.Black.copy(alpha = ScrimAlpha)).padding(padding).padding(spacing.m)
            .testTag(PlayerTags.OVERLAY),
        verticalArrangement = Arrangement.spacedBy(spacing.s),
    ) {
        if (state.player.isLive) {
            TelvyText(
                stringResource(Res.string.video_live_badge),
                style = TelvyTheme.typography.labelLarge,
                color = Color.White,
                modifier = Modifier.background(LiveRed).padding(horizontal = spacing.s).testTag(PlayerTags.LIVE),
            )
        }
        Row(
            modifier = Modifier.dpadFocusGroup().testTag(PlayerTags.CONTROLS),
            horizontalArrangement = Arrangement.spacedBy(spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val playing = state.player.playWhenReady && state.player.status != PlaybackStatus.Ended
            ControlButton(
                icon = if (playing) TelvyIcon.Pause else TelvyIcon.Play,
                description = stringResource(if (playing) Res.string.player_pause else Res.string.player_play),
                tag = PlayerTags.PLAY_PAUSE,
                modifier = Modifier.focusRequester(playPauseFocus),
                onClick = actions.withActivity(vm::togglePlayPause),
            )
            if (state.resumedFrom != null) {
                TelvyButton(
                    onClick = actions.withActivity(vm::startOver),
                    style = TelvyButtonStyle.Secondary,
                    modifier = Modifier.testTag(PlayerTags.START_OVER),
                ) { TelvyText(stringResource(Res.string.player_start_over), style = TelvyTheme.typography.labelLarge) }
            }
            ControlButton(TelvyIcon.Replay10, stringResource(Res.string.player_replay), PlayerTags.REPLAY) {
                vm.onUserActivity()
                vm.seekBy(-PlayerViewModel.SeekStep)
            }
            ControlButton(TelvyIcon.Forward10, stringResource(Res.string.player_forward), PlayerTags.FORWARD) {
                vm.onUserActivity()
                vm.seekBy(PlayerViewModel.SeekStep)
            }
            if (state.hasNext) {
                ControlButton(TelvyIcon.SkipNext, stringResource(Res.string.player_next), PlayerTags.NEXT) {
                    vm.playUpNext()
                }
            }
            if (onOpenDetails != null) {
                TelvyButton(
                    onClick = {
                        vm.pauseForDetails()
                        onOpenDetails(state.videoId)
                    },
                    style = TelvyButtonStyle.Secondary,
                    modifier = Modifier.testTag(PlayerTags.DETAILS),
                ) { TelvyText(stringResource(Res.string.player_details), style = TelvyTheme.typography.labelLarge) }
            }
            ControlButton(TelvyIcon.Settings, stringResource(Res.string.player_settings), PlayerTags.SETTINGS) {
                vm.openMenu(PlayerMenu.Main)
            }
            ControlButton(TelvyIcon.Subtitles, stringResource(Res.string.player_menu_subtitles), PlayerTags.SUBTITLES) {
                vm.openMenu(PlayerMenu.Subtitles)
            }
            if (pictureInPicture != null) {
                ControlButton(TelvyIcon.PictureInPicture, stringResource(Res.string.player_pip), PlayerTags.PIP) {
                    pictureInPicture.enter()
                }
            }
            if (fullscreen != null) {
                ControlButton(
                    icon = if (isFullscreen) TelvyIcon.FullscreenExit else TelvyIcon.Fullscreen,
                    description = stringResource(
                        if (isFullscreen) Res.string.player_fullscreen_exit else Res.string.player_fullscreen,
                    ),
                    tag = PlayerTags.FULLSCREEN,
                    onClick = actions.withActivity(actions::toggleFullscreen),
                )
            }
        }
        SeekBar(state, actions)
    }
}

@Composable
internal fun ControlButton(
    icon: TelvyIcon,
    description: String,
    tag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    TelvyButton(onClick = onClick, style = TelvyButtonStyle.Secondary, modifier = modifier.testTag(tag)) {
        TelvyIcon(icon, contentDescription = description, tint = TelvyTheme.colors.onSurfaceVariant)
    }
}

@Composable
internal fun SeekBar(state: PlayerUiState, actions: PlayerActions) {
    val vm = actions.viewModel
    val description = stringResource(Res.string.player_seek_bar)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
    ) {
        TimelineBar(
            state = state,
            modifier = Modifier.weight(1f).height(SeekBarHeight)
                .semantics { contentDescription = description }
                .testTag(PlayerTags.SEEK_BAR)
                .onKeyEvent { event ->
                    val forward = when (event.key) {
                        Key.DirectionLeft -> false
                        Key.DirectionRight -> true
                        else -> return@onKeyEvent false
                    }
                    if (event.type == KeyEventType.KeyDown) {
                        vm.onUserActivity()
                        vm.seekBy(if (forward) PlayerViewModel.SeekStep else -PlayerViewModel.SeekStep)
                    }
                    true
                }
                .focusable(),
            onSeek = { fraction ->
                state.progress.duration?.let { vm.seekTo(it * fraction.toDouble()) }
                vm.onUserActivity()
            },
        )
        TelvyText(timeLabel(state), color = Color.White, modifier = Modifier.testTag(PlayerTags.TIME))
    }
}

@Composable
internal fun SeekFlash(state: PlayerUiState, generation: Int, onDone: () -> Unit) {
    LaunchedEffect(generation) {
        delay(SeekFlashDuration)
        onDone()
    }
    Box(Modifier.fillMaxSize().padding(LocalAdaptiveInfo.current.contentPadding).padding(TelvyTheme.spacing.m)) {
        Row(
            modifier = Modifier.align(Alignment.BottomCenter).testTag(PlayerTags.SEEK_FLASH),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
        ) {
            TimelineBar(state, Modifier.weight(1f).height(SeekBarHeight), onSeek = null)
            TelvyText(timeLabel(state), color = Color.White)
        }
    }
}

@Composable
internal fun BoxScope.Cues(state: PlayerUiState) {
    if (state.cues.isEmpty()) return
    val tv = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
    val bottom = if (state.overlayVisible) CueLiftedPadding else CuePadding
    // Plain text (player-api §7 decision 7): markup in cues is shown literally, never parsed.
    TelvyText(
        text = state.cues.joinToString("\n") { it.text },
        style = if (tv) TelvyTheme.typography.titleLarge else TelvyTheme.typography.bodyLarge,
        color = Color.White,
        maxLines = MaxCueLines,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottom)
            .background(Color.Black.copy(alpha = CueScrimAlpha)).padding(horizontal = 8.dp, vertical = 4.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(PlayerTags.CUES),
    )
}

/** The transient "Resumed at m:ss" message (library §3.7 step 3). */
@Composable
internal fun BoxScope.ResumedMessage(position: Duration) {
    val spacing = TelvyTheme.spacing
    TelvyText(
        stringResource(Res.string.player_resumed_at, TelvyFormat.duration(position)),
        color = Color.White,
        modifier = Modifier.align(Alignment.TopCenter).padding(LocalAdaptiveInfo.current.contentPadding)
            .padding(spacing.m).background(Color.Black.copy(alpha = ScrimAlpha)).padding(spacing.s)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(PlayerTags.RESUMED),
    )
}

@Composable
internal fun BoxScope.SidePrompts(state: PlayerUiState, actions: PlayerActions) {
    val vm = actions.viewModel
    val spacing = TelvyTheme.spacing
    val padding = LocalAdaptiveInfo.current.contentPadding
    state.skipped?.let { segment ->
        TelvyText(
            stringResource(Res.string.player_skipped, segmentCategoryLabel(segment.category)),
            color = Color.White,
            modifier = Modifier.align(Alignment.TopCenter).padding(padding).padding(spacing.m)
                .background(Color.Black.copy(alpha = ScrimAlpha)).padding(spacing.s).testTag(PlayerTags.SKIPPED),
        )
    }
    Column(
        modifier = Modifier.align(Alignment.CenterEnd).padding(padding).padding(spacing.m).dpadFocusGroup(),
        verticalArrangement = Arrangement.spacedBy(spacing.s),
        horizontalAlignment = Alignment.End,
    ) {
        state.segmentPrompt?.let { segment ->
            TelvyButton(onClick = actions.withActivity(vm::skipSegment), modifier = Modifier.testTag(PlayerTags.SKIP)) {
                TelvyText(
                    stringResource(Res.string.player_skip_segment, segmentCategoryLabel(segment.category)),
                    style = TelvyTheme.typography.labelLarge,
                )
            }
        }
        state.upNext?.let { upNext ->
            Column(
                modifier = Modifier.widthIn(max = UpNextWidth).background(TelvyTheme.colors.surface)
                    .padding(spacing.m).testTag(PlayerTags.UP_NEXT),
                verticalArrangement = Arrangement.spacedBy(spacing.s),
            ) {
                val countdown = upNext.countdown
                TelvyText(
                    if (countdown != null) {
                        stringResource(Res.string.player_up_next_countdown, countdown.inWholeSeconds.toInt())
                    } else {
                        stringResource(Res.string.player_up_next)
                    },
                    style = TelvyTheme.typography.labelLarge,
                )
                TelvyText(upNext.video.title, style = TelvyTheme.typography.titleMedium, maxLines = 2)
                Row(horizontalArrangement = Arrangement.spacedBy(spacing.s)) {
                    TelvyButton(onClick = vm::playUpNext, modifier = Modifier.testTag(PlayerTags.UP_NEXT_PLAY)) {
                        TelvyText(stringResource(Res.string.player_play_now), style = TelvyTheme.typography.labelLarge)
                    }
                    TelvyButton(onClick = vm::cancelUpNext, style = TelvyButtonStyle.Secondary) {
                        TelvyText(stringResource(Res.string.action_cancel), style = TelvyTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ErrorOverlay(error: PlayerScreenError, onRetry: () -> Unit, onBack: () -> Unit) {
    val retryFocus = remember { FocusRequester() }
    val backFocus = remember { FocusRequester() }
    Column(
        modifier = Modifier.fillMaxSize().background(Color.Black).padding(TelvyTheme.spacing.l)
            .testTag(PlayerTags.ERROR),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val message = when (error) {
            is PlayerScreenError.Resolve -> error.error.localizedMessage()
            is PlayerScreenError.Playback -> error.error.localizedMessage()
            PlayerScreenError.EngineUnavailable -> stringResource(Res.string.error_player_unavailable)
        }
        val showRetry = when (error) {
            is PlayerScreenError.Resolve -> error.error.isRetryable
            is PlayerScreenError.Playback -> true
            PlayerScreenError.EngineUnavailable -> false
        }
        TelvyText(message, style = TelvyTheme.typography.titleMedium, color = Color.White)
        Row(horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m)) {
            if (showRetry) {
                TelvyButton(onClick = onRetry, modifier = Modifier.initialFocus(retryFocus).testTag(PlayerTags.RETRY)) {
                    TelvyText(stringResource(Res.string.action_retry), style = TelvyTheme.typography.labelLarge)
                }
            }
            TelvyButton(
                onClick = onBack,
                style = TelvyButtonStyle.Secondary,
                modifier = (if (showRetry) Modifier else Modifier.initialFocus(backFocus)).testTag(PlayerTags.BACK),
            ) { TelvyText(stringResource(Res.string.action_back), style = TelvyTheme.typography.labelLarge) }
        }
    }
}

@Composable
internal fun timeLabel(state: PlayerUiState): String {
    val position = TelvyFormat.duration(state.progress.position)
    val duration = state.progress.duration
    return if (state.player.isLive || duration == null) {
        position
    } else {
        stringResource(Res.string.player_time, position, TelvyFormat.duration(duration))
    }
}

@Composable
internal fun segmentCategoryLabel(category: SegmentCategory): String = stringResource(category.resource())

private fun SegmentCategory.resource(): StringResource = when (this) {
    SegmentCategory.Sponsor -> Res.string.segment_sponsor
    SegmentCategory.SelfPromo -> Res.string.segment_self_promo
    SegmentCategory.Interaction -> Res.string.segment_interaction
    SegmentCategory.Intro -> Res.string.segment_intro
    SegmentCategory.Outro -> Res.string.segment_outro
    SegmentCategory.Preview -> Res.string.segment_preview
    SegmentCategory.MusicOfftopic -> Res.string.segment_music_offtopic
    SegmentCategory.Filler -> Res.string.segment_filler
}
