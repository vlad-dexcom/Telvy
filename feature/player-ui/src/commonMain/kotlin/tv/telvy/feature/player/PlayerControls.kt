@file:Suppress("TooManyFunctions") // Small private control building blocks of one overlay.

package tv.telvy.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.player_details
import tv.telvy.core.resources.player_forward
import tv.telvy.core.resources.player_fullscreen
import tv.telvy.core.resources.player_fullscreen_exit
import tv.telvy.core.resources.player_menu_subtitles
import tv.telvy.core.resources.player_next
import tv.telvy.core.resources.player_pause
import tv.telvy.core.resources.player_pip
import tv.telvy.core.resources.player_play
import tv.telvy.core.resources.player_replay
import tv.telvy.core.resources.player_settings
import tv.telvy.core.resources.player_start_over
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.TelvyIconButton
import tv.telvy.core.ui.viewCountText
import tv.telvy.data.youtube.api.Chapter
import tv.telvy.player.api.PlaybackProgress
import tv.telvy.player.api.PlaybackStatus

/**
 * The overlay (player-overlay-restyle §3.3): the top panel and the bottom panel (controls → chapter/time line → seek
 * bar → TV key hints), each drawing its own warm gradient scrim band. On Phone the replay/play/forward cluster is
 * centred over the video (§3.3.2). It stays composed while hidden (tv-performance F4, see [PlayingLayers]); playback
 * progress is read only by the seek bar, the time label and the chapter title (F3).
 */
@Suppress("LongMethod", "LongParameterList")
@Composable
internal fun BoxScope.Overlay(
    state: PlayerUiState,
    progress: State<PlaybackProgress>,
    actions: PlayerActions,
    playPauseFocus: FocusRequester,
    hooks: OverlayHooks,
    obstacles: CueObstacles,
) {
    LocalPlayerProbe.current?.let { probe ->
        remember(probe) { probe.overlayCreations++ }
        SideEffect { probe.overlayCompositions++ }
    }
    val deviceType = LocalAdaptiveInfo.current.deviceType
    val phone = deviceType == DeviceType.Phone
    val padding = LocalAdaptiveInfo.current.contentPadding
    val spacing = TelvyTheme.spacing
    val scrim = TelvyTheme.colors.scrim
    // Scrim bands (§3.3, tv-performance F5): scrim at the window edge, clear at the panel's inner edge.
    val topBand = remember(scrim) { Brush.verticalGradient(listOf(scrim, scrim.copy(alpha = 0f))) }
    val bottomBand = remember(scrim) { Brush.verticalGradient(listOf(scrim.copy(alpha = 0f), scrim)) }
    var seekBarFocused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.align(Alignment.TopStart).fillMaxWidth().background(topBand)
            .padding(padding).padding(overlayInset()).testTag(PlayerTags.OVERLAY_TOP),
        horizontalArrangement = Arrangement.spacedBy(spacing.m),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(spacing.s)) {
            state.title?.let { OverlayTitle(state.videoId, it) }
            viewCountText(state.viewCount).takeIf { it.isNotEmpty() }?.let { views ->
                TelvyText(
                    views,
                    style = TelvyTheme.typography.labelLarge,
                    color = TelvyTheme.colors.onScrim,
                    maxLines = 1,
                    modifier = Modifier.testTag(PlayerTags.VIEWS),
                )
            }
            state.channel?.let { channel -> channel.id?.let { id -> channel to id } }?.let { (channel, id) ->
                TelvyButton(
                    onClick = actions.withActivity { hooks.onOpenChannel(id) },
                    style = TelvyButtonStyle.Secondary,
                    modifier = Modifier.testTag(PlayerTags.CHANNEL),
                ) { TelvyText(channel.name, style = TelvyTheme.typography.labelLarge) }
            }
        }
        if (phone) {
            hooks.castButton?.let { cast -> Box(Modifier.testTag(PlayerTags.CAST)) { cast() } }
            SettingsButton(actions)
        }
    }
    if (phone) {
        PhoneCentreControls(state, actions, playPauseFocus, Modifier.align(Alignment.Center))
    }
    Column(
        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(bottomBand)
            .padding(padding).padding(overlayInset()).testTag(PlayerTags.OVERLAY),
        verticalArrangement = Arrangement.spacedBy(spacing.s),
    ) {
        val obstacle = Modifier.cueObstacle(obstacles, CueObstacle.Bottom, inOverlay = true)
        if (!phone) ControlsRow(state, actions, playPauseFocus, hooks, obstacle)
        ChapterTimeLine(
            state = state,
            progress = progress,
            actions = actions,
            hooks = hooks,
            modifier = if (phone) obstacle else Modifier,
        )
        SeekBar(state, progress, actions, onFocusChanged = { seekBarFocused = it })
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
    LocalPlayerProbe.current?.let { probe -> SideEffect { probe.controlsCompositions++ } }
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
    LocalPlayerProbe.current?.let { probe -> SideEffect { probe.controlsCompositions++ } }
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
private fun ChapterTimeLine(
    state: PlayerUiState,
    progress: State<PlaybackProgress>,
    actions: PlayerActions,
    hooks: OverlayHooks,
    modifier: Modifier,
) {
    val phone = LocalAdaptiveInfo.current.deviceType == DeviceType.Phone
    val spacing = TelvyTheme.spacing
    // progressive-seek §3.5/§3.7: during a seek gesture the chapter and the time follow the preview.
    val preview = rememberPreviewProgress(progress)
    // #87 follow-up: the preview cluster above the bar covers this line during a gesture and shows its chapter and
    // time instead, so the line is hidden then (draw phase only; its semantics stay). Phone has no seek gestures.
    val scrub = LocalSeekScrub.current
    val hideWhileScrubbing = if (phone) {
        Modifier
    } else {
        Modifier.graphicsLayer { alpha = if (scrub.value != null) 0f else 1f }
    }
    Row(
        modifier = modifier.fillMaxWidth().then(hideWhileScrubbing).testTag(PlayerTags.TIME_LINE),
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
            if (!state.player.isLive) ChapterTitle(state.chapters, preview)
        }
        if (state.player.isLive) LiveLabel()
        TimeText(preview, state.player.isLive, Modifier.testTag(PlayerTags.TIME))
        if (phone) {
            SubtitlesButton(actions)
            ToolButtons(actions, hooks)
        }
    }
}

/** The current chapter's title (§3.3 item 2); recomposes only when the chapter changes. */
@Composable
private fun ChapterTitle(chapters: List<Chapter>, progress: State<PlaybackProgress>) {
    val chapter by remember(chapters, progress) {
        derivedStateOf { currentChapter(chapters, progress.value.position) }
    }
    val title = chapter?.title ?: return
    TelvyText(
        title,
        style = TelvyTheme.typography.labelLarge,
        color = TelvyTheme.colors.onScrim,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.testTag(PlayerTags.CHAPTER_TITLE),
    )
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

/** Start over (library §3.7): a skip-to-start icon button; seeks to 0. */
@Composable
private fun StartOverButton(actions: PlayerActions) {
    IconAction(
        TelvyIcon.SkipPrevious,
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

/** Details (§3.3.1): pill `TelvyButton(Secondary)` as tall as the standard icon button. */
@Composable
private fun TextAction(label: String, tag: String, onClick: () -> Unit) {
    TelvyButton(
        onClick = onClick,
        style = TelvyButtonStyle.Secondary,
        modifier = Modifier.height(iconButtonSize()).testTag(tag),
    ) { TelvyText(label, style = TelvyTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

/**
 * Inset of the overlay panels inside the safe area (player-overlay-restyle §3.3): none on TV, so the panels sit
 * exactly on the 48/27dp safe area; `spacing.m` on phone/desktop (unchanged).
 */
@Composable
@ReadOnlyComposable
internal fun overlayInset(): Dp =
    if (LocalAdaptiveInfo.current.deviceType == DeviceType.Tv) 0.dp else TelvyTheme.spacing.m
