package tv.telvy.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.ElevationLevel
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.tabularNumbers
import tv.telvy.core.designsystem.theme.telvyElevation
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
import tv.telvy.core.ui.LocalVideoBranding
import tv.telvy.core.ui.TelvyFormat
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.TelvyIconButton
import tv.telvy.core.ui.TelvyImage
import tv.telvy.core.ui.VideoBranding
import tv.telvy.core.ui.isRetryable
import tv.telvy.core.ui.localizedMessage
import tv.telvy.player.api.PlaybackStatus
import kotlin.math.roundToInt

/** Everything the overlay needs from [PlayerScreen] besides the state. */
internal class OverlayHooks(
    val onOpenChannel: (ChannelId) -> Unit,
    val onOpenDetails: ((VideoId) -> Unit)?,
    val pictureInPicture: PictureInPictureControl?,
    val fullscreen: FullscreenControl?,
    val isFullscreen: Boolean,
)

/**
 * The visible overlay (player-overlay-restyle §3.3): one warm gradient scrim following the measured panel heights,
 * the top panel, and the bottom panel (controls → chapter/time line → seek bar → TV key hints). On Phone the
 * replay/play/forward cluster is centred over the video (§3.3.2).
 */
@Suppress("LongMethod")
@Composable
internal fun BoxScope.Overlay(
    state: PlayerUiState,
    actions: PlayerActions,
    playPauseFocus: FocusRequester,
    hooks: OverlayHooks,
    obstacles: CueObstacles,
) {
    val deviceType = LocalAdaptiveInfo.current.deviceType
    val phone = deviceType == DeviceType.Phone
    val padding = LocalAdaptiveInfo.current.contentPadding
    val spacing = TelvyTheme.spacing
    val scrim = TelvyTheme.colors.scrim
    var topHeight by remember { mutableIntStateOf(0) }
    var bottomHeight by remember { mutableIntStateOf(0) }
    var seekBarFocused by remember { mutableStateOf(false) }
    // The single scrim layer (§3.3): scrim at both edges, clear between the panels; heights are read in draw only.
    Box(
        Modifier.matchParentSize().drawBehind {
            if (size.height <= 0f) return@drawBehind
            val clear = scrim.copy(alpha = 0f)
            val top = (topHeight / size.height).coerceIn(0f, 1f)
            val bottom = (1f - bottomHeight / size.height).coerceIn(top, 1f)
            drawRect(Brush.verticalGradient(0f to scrim, top to clear, bottom to clear, 1f to scrim))
        },
    )
    Row(
        modifier = Modifier.align(Alignment.TopStart).fillMaxWidth().onSizeChanged { topHeight = it.height }
            .padding(padding).padding(spacing.m).testTag(PlayerTags.OVERLAY_TOP),
        horizontalArrangement = Arrangement.spacedBy(spacing.m),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(spacing.s)) {
            state.title?.let { OverlayTitle(state.videoId, it) }
            state.channel?.let { channel ->
                TelvyButton(
                    onClick = actions.withActivity { hooks.onOpenChannel(channel.id) },
                    style = TelvyButtonStyle.Secondary,
                    modifier = Modifier.testTag(PlayerTags.CHANNEL),
                ) { TelvyText(channel.name, style = TelvyTheme.typography.labelLarge) }
            }
        }
        if (phone) SettingsButton(actions)
    }
    if (phone) {
        PhoneCentreControls(state, actions, playPauseFocus, Modifier.align(Alignment.Center))
    }
    Column(
        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { bottomHeight = it.height }
            .padding(padding).padding(spacing.m).testTag(PlayerTags.OVERLAY),
        verticalArrangement = Arrangement.spacedBy(spacing.s),
    ) {
        if (!phone) {
            ControlsRow(state, actions, playPauseFocus, hooks, Modifier.cueObstacle(obstacles, CueObstacle.Bottom))
        }
        ChapterTimeLine(
            state = state,
            actions = actions,
            hooks = hooks,
            modifier = if (phone) Modifier.cueObstacle(obstacles, CueObstacle.Bottom) else Modifier,
        )
        SeekBar(state, actions, onFocusChanged = { seekBarFocused = it })
        if (deviceType == DeviceType.Tv && state.menu == null) KeyHintsBar(seekBarFocused)
    }
}

/** TV/Desktop controls row (§3.3.1): today's focus order; the spacer only pushes the tools to the end. */
@Suppress("LongMethod")
@Composable
private fun ControlsRow(
    state: PlayerUiState,
    actions: PlayerActions,
    playPauseFocus: FocusRequester,
    hooks: OverlayHooks,
    modifier: Modifier,
) {
    val vm = actions.viewModel
    Row(
        modifier = modifier.fillMaxWidth().dpadFocusGroup().testTag(PlayerTags.CONTROLS),
        horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayPause(state, actions, playPauseFocus)
        if (state.resumedFrom != null) StartOverButton(actions)
        ReplayButton(actions)
        ForwardButton(actions)
        if (state.hasNext) NextButton(actions)
        val openDetails = hooks.onOpenDetails
        if (openDetails != null) {
            TextAction(stringResource(Res.string.player_details), PlayerTags.DETAILS) {
                vm.pauseForDetails()
                openDetails(state.videoId)
            }
        }
        Spacer(Modifier.weight(1f))
        SettingsButton(actions)
        SubtitlesButton(actions)
        ToolButtons(actions, hooks)
    }
}

/** Phone (§3.3.2): replay · play/pause · forward (· next), with play/pause exactly at the horizontal centre. */
@Composable
private fun PhoneCentreControls(
    state: PlayerUiState,
    actions: PlayerActions,
    playPauseFocus: FocusRequester,
    modifier: Modifier,
) {
    val spacing = TelvyTheme.spacing
    Row(
        modifier = modifier.fillMaxWidth().dpadFocusGroup().testTag(PlayerTags.CONTROLS),
        horizontalArrangement = Arrangement.spacedBy(spacing.l),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { ReplayButton(actions) }
        PlayPause(state, actions, playPauseFocus)
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ForwardButton(actions)
            if (state.hasNext) NextButton(actions)
        }
    }
}

/**
 * The non-focusable chapter/time line (§3.3 item 2): current chapter title, LIVE badge and time label; on Phone it
 * also holds Start over (start) and Subtitles/PiP/Fullscreen (end).
 */
@Composable
private fun ChapterTimeLine(state: PlayerUiState, actions: PlayerActions, hooks: OverlayHooks, modifier: Modifier) {
    val phone = LocalAdaptiveInfo.current.deviceType == DeviceType.Phone
    val colors = TelvyTheme.colors
    val spacing = TelvyTheme.spacing
    val chapter = if (state.player.isLive) null else currentChapter(state.chapters, state.progress.position)
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Measured last (weight): on a narrow phone the chapter title, then Start over, give way to the rest.
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (phone && state.resumedFrom != null) StartOverButton(actions)
            if (chapter != null) {
                TelvyText(
                    chapter.title,
                    style = TelvyTheme.typography.labelLarge,
                    color = colors.onScrim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(PlayerTags.CHAPTER_TITLE),
                )
            }
        }
        if (state.player.isLive) LiveLabel()
        TelvyText(
            timeLabel(state),
            style = TelvyTheme.typography.labelLarge.tabularNumbers(),
            color = colors.onScrim,
            maxLines = 1,
            modifier = Modifier.testTag(PlayerTags.TIME),
        )
        if (phone) {
            SubtitlesButton(actions)
            ToolButtons(actions, hooks)
        }
    }
}

@Composable
private fun PlayPause(state: PlayerUiState, actions: PlayerActions, playPauseFocus: FocusRequester) {
    val playing = state.player.playWhenReady && state.player.status != PlaybackStatus.Ended
    PlayPauseButton(
        icon = if (playing) TelvyIcon.Pause else TelvyIcon.Play,
        contentDescription = stringResource(if (playing) Res.string.player_pause else Res.string.player_play),
        onClick = actions.withActivity(actions.viewModel::togglePlayPause),
        modifier = Modifier.focusRequester(playPauseFocus).testTag(PlayerTags.PLAY_PAUSE),
    )
}

@Composable
private fun StartOverButton(actions: PlayerActions) {
    TextAction(
        stringResource(Res.string.player_start_over),
        PlayerTags.START_OVER,
        actions.withActivity(actions.viewModel::startOver),
    )
}

@Composable
private fun ReplayButton(actions: PlayerActions) {
    IconAction(TelvyIcon.Replay10, stringResource(Res.string.player_replay), PlayerTags.REPLAY) {
        actions.viewModel.onUserActivity()
        actions.viewModel.seekBy(-PlayerViewModel.SeekStep)
    }
}

@Composable
private fun ForwardButton(actions: PlayerActions) {
    IconAction(TelvyIcon.Forward10, stringResource(Res.string.player_forward), PlayerTags.FORWARD) {
        actions.viewModel.onUserActivity()
        actions.viewModel.seekBy(PlayerViewModel.SeekStep)
    }
}

@Composable
private fun NextButton(actions: PlayerActions) {
    IconAction(TelvyIcon.SkipNext, stringResource(Res.string.player_next), PlayerTags.NEXT) {
        actions.viewModel.playUpNext()
    }
}

@Composable
private fun SettingsButton(actions: PlayerActions) {
    IconAction(TelvyIcon.Settings, stringResource(Res.string.player_settings), PlayerTags.SETTINGS) {
        actions.viewModel.openMenu(PlayerMenu.Main)
    }
}

@Composable
private fun SubtitlesButton(actions: PlayerActions) {
    IconAction(TelvyIcon.Subtitles, stringResource(Res.string.player_menu_subtitles), PlayerTags.SUBTITLES) {
        actions.viewModel.openMenu(PlayerMenu.Subtitles)
    }
}

/** PiP and fullscreen, each only with its hook (AC-41). */
@Composable
private fun ToolButtons(actions: PlayerActions, hooks: OverlayHooks) {
    val pip = hooks.pictureInPicture
    if (pip != null) {
        IconAction(TelvyIcon.PictureInPicture, stringResource(Res.string.player_pip), PlayerTags.PIP) { pip.enter() }
    }
    if (hooks.fullscreen != null) {
        IconAction(
            icon = if (hooks.isFullscreen) TelvyIcon.FullscreenExit else TelvyIcon.Fullscreen,
            description = stringResource(
                if (hooks.isFullscreen) Res.string.player_fullscreen_exit else Res.string.player_fullscreen,
            ),
            tag = PlayerTags.FULLSCREEN,
            onClick = actions.withActivity(actions::toggleFullscreen),
        )
    }
}

@Composable
private fun IconAction(icon: TelvyIcon, description: String, tag: String, onClick: () -> Unit) {
    TelvyIconButton(icon = icon, contentDescription = description, onClick = onClick, modifier = Modifier.testTag(tag))
}

/** Start over / Details (§3.3.1): pill `TelvyButton(Secondary)` as tall as the standard icon button. */
@Composable
private fun TextAction(label: String, tag: String, onClick: () -> Unit) {
    TelvyButton(
        onClick = onClick,
        style = TelvyButtonStyle.Secondary,
        modifier = Modifier.height(iconButtonSize()).testTag(tag),
    ) { TelvyText(label, style = TelvyTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

/**
 * The focusable seek bar (§3.4): Left/Right seek ±[PlayerViewModel.SeekStep], a tap seeks to the fraction. Focus
 * only changes the drawing (thicker track, larger thumb); the bar keeps its bounds.
 */
@Composable
internal fun SeekBar(state: PlayerUiState, actions: PlayerActions, onFocusChanged: (Boolean) -> Unit = {}) {
    val vm = actions.viewModel
    val description = stringResource(Res.string.player_seek_bar)
    var focused by remember { mutableStateOf(false) }
    TimelineBar(
        state = state,
        modifier = Modifier.fillMaxWidth().height(seekBarHeight())
            .semantics { contentDescription = description }
            .testTag(PlayerTags.SEEK_BAR)
            .onFocusChanged {
                focused = it.isFocused
                onFocusChanged(it.isFocused)
            }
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
        active = focused,
        thumb = true,
    )
}

/** [SeekBarHeight], × 1.25 on TV (§3.4). */
@Composable
private fun seekBarHeight(): Dp =
    if (LocalAdaptiveInfo.current.deviceType == DeviceType.Tv) SeekBarHeight * TvScale else SeekBarHeight

/** Seek feedback while the overlay is hidden (§3.4): thin bar and time on the bottom scrim's strong end. */
@Composable
internal fun BoxScope.SeekFlash(state: PlayerUiState, generation: Int, obstacles: CueObstacles, onDone: () -> Unit) {
    LaunchedEffect(generation) {
        delay(SeekFlashDuration)
        onDone()
    }
    val scrim = TelvyTheme.colors.scrim
    Row(
        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(scrim.copy(alpha = 0f), scrim)))
            .padding(LocalAdaptiveInfo.current.contentPadding).padding(TelvyTheme.spacing.m)
            .cueObstacle(obstacles, CueObstacle.Bottom)
            .testTag(PlayerTags.SEEK_FLASH),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
    ) {
        TimelineBar(state, Modifier.weight(1f).height(seekBarHeight()), onSeek = null)
        TelvyText(
            timeLabel(state),
            style = TelvyTheme.typography.labelLarge.tabularNumbers(),
            color = TelvyTheme.colors.onScrim,
        )
    }
}

/**
 * Subtitle cue (features-public §3.7.5, player-overlay-restyle §3.9): literal text on `colors.scrim`, its bottom
 * `spacing.s` above the highest bottom obstacle (or [CuePadding] above the window bottom), centred in the area left of
 * any end obstacle. Obstacles are read in the layout phase only.
 */
@Composable
internal fun BoxScope.Cues(state: PlayerUiState, obstacles: CueObstacles) {
    if (state.cues.isEmpty()) return
    val tv = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
    val colors = TelvyTheme.colors
    val spacing = TelvyTheme.spacing
    val padding = LocalAdaptiveInfo.current.contentPadding
    val direction = LocalLayoutDirection.current
    Layout(
        content = {
            // Plain text (player-api §7 decision 7): markup in cues is shown literally, never parsed.
            TelvyText(
                text = state.cues.joinToString("\n") { it.text },
                style = if (tv) TelvyTheme.typography.titleLarge else TelvyTheme.typography.bodyLarge,
                color = colors.onScrim,
                maxLines = MaxCueLines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.background(colors.scrim, TelvyTheme.shapes.small)
                    .padding(horizontal = spacing.s, vertical = spacing.xs)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag(PlayerTags.CUES),
            )
        },
        modifier = Modifier.matchParentSize().onGloballyPositioned { obstacles.origin = it.positionInWindow() },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val origin = obstacles.origin
        val end = obstacles.end?.let { (it - origin.x).roundToInt().coerceIn(0, width) } ?: width
        val bottom = obstacles.bottom?.let { (it - origin.y).roundToInt() - spacing.s.roundToPx() }
            ?: (height - CuePadding.roundToPx())
        val side = spacing.m.roundToPx()
        // Inside the content padding (TV overscan) and clear of any end obstacle.
        val start = padding.calculateLeftPadding(direction).roundToPx() + side
        val stop = minOf(end, width - padding.calculateRightPadding(direction).roundToPx()) - side
        val cue = measurables.single().measure(Constraints(maxWidth = (stop - start).coerceAtLeast(0)))
        layout(width, height) {
            cue.place(x = start + (stop - start - cue.width) / 2, y = (bottom - cue.height).coerceAtLeast(0))
        }
    }
}

/** Skipped toast, Skip button and Up next card (§3.5, §3.6). */
@Composable
internal fun BoxScope.SidePrompts(state: PlayerUiState, actions: PlayerActions, obstacles: CueObstacles) {
    val vm = actions.viewModel
    val spacing = TelvyTheme.spacing
    val padding = LocalAdaptiveInfo.current.contentPadding
    state.skipped?.let { segment ->
        PlayerToast(
            text = stringResource(Res.string.player_skipped, segmentCategoryLabel(segment.category)),
            icon = TelvyIcon.Check,
            modifier = Modifier.align(Alignment.TopCenter).padding(padding).padding(spacing.m)
                .testTag(PlayerTags.SKIPPED),
        )
    }
    val shown = state.segmentPrompt != null || state.upNext != null
    Column(
        modifier = Modifier.align(Alignment.CenterEnd).padding(padding).padding(spacing.m)
            .then(if (shown) Modifier.cueObstacle(obstacles, CueObstacle.End) else Modifier)
            .dpadFocusGroup(),
        verticalArrangement = Arrangement.spacedBy(spacing.s),
        horizontalAlignment = Alignment.End,
    ) {
        state.segmentPrompt?.let { segment ->
            TelvyButton(
                onClick = actions.withActivity(vm::skipSegment),
                style = TelvyButtonStyle.Secondary,
                modifier = Modifier.testTag(PlayerTags.SKIP),
            ) {
                TelvyIcon(TelvyIcon.SkipNext, contentDescription = null, size = 20.dp)
                TelvyText(
                    stringResource(Res.string.player_skip_segment, segmentCategoryLabel(segment.category)),
                    style = TelvyTheme.typography.labelLarge,
                )
            }
        }
        state.upNext?.let { UpNextCard(it, vm) }
    }
}

/** Up next (§3.6): thumbnail, label, gold countdown bar, branded title, Play now / Cancel. */
@Composable
private fun UpNextCard(upNext: UpNext, vm: PlayerViewModel) {
    val colors = TelvyTheme.colors
    val spacing = TelvyTheme.spacing
    val shape = TelvyTheme.shapes.large
    val brandingProvider = LocalVideoBranding.current
    val branding by produceState<VideoBranding?>(null, upNext.video.id, brandingProvider) {
        value = brandingProvider.branding(upNext.video.id)
    }
    Column(
        modifier = Modifier.widthIn(max = UpNextWidth).telvyElevation(ElevationLevel.Level3, shape)
            .padding(spacing.m).testTag(PlayerTags.UP_NEXT),
        verticalArrangement = Arrangement.spacedBy(spacing.s),
    ) {
        val thumbnail = branding?.thumbnail
        TelvyImage(
            thumbnails = thumbnail?.let(::listOf) ?: upNext.video.thumbnails,
            contentDescription = null,
            modifier = Modifier.fillMaxWidth().aspectRatio(ThumbnailRatio).testTag(PlayerTags.UP_NEXT_THUMBNAIL),
            shape = TelvyTheme.shapes.medium,
            fallback = if (thumbnail != null) upNext.video.thumbnails else emptyList(),
        )
        val countdown = upNext.countdown
        TelvyText(
            if (countdown != null) {
                stringResource(Res.string.player_up_next_countdown, countdown.inWholeSeconds.toInt())
            } else {
                stringResource(Res.string.player_up_next)
            },
            style = TelvyTheme.typography.labelLarge,
            color = colors.onSurfaceVariant,
        )
        if (countdown != null) {
            val fill = (countdown / PlayerViewModel.UpNextCountdown).toFloat().coerceIn(0f, 1f)
            val track = colors.outlineStrong
            val bar = colors.primary
            Box(
                Modifier.fillMaxWidth().height(CountdownBarHeight).testTag(PlayerTags.UP_NEXT_COUNTDOWN)
                    .drawBehind {
                        drawRect(track)
                        drawRect(bar, size = Size(size.width * fill, size.height))
                    },
            )
        }
        TelvyText(
            branding?.title ?: upNext.video.title,
            style = TelvyTheme.typography.titleMedium,
            color = colors.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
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
        TelvyText(message, style = TelvyTheme.typography.titleMedium, color = TelvyTheme.colors.onScrim)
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
