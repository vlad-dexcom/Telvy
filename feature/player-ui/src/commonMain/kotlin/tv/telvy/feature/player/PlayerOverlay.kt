package tv.telvy.feature.player

import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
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
import tv.telvy.core.designsystem.theme.telvyElevation
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_back
import tv.telvy.core.resources.action_cancel
import tv.telvy.core.resources.action_retry
import tv.telvy.core.resources.error_player_unavailable
import tv.telvy.core.resources.player_play_now
import tv.telvy.core.resources.player_seek_bar
import tv.telvy.core.resources.player_skip_segment
import tv.telvy.core.resources.player_skipped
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
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.TelvyImage
import tv.telvy.core.ui.VideoBranding
import tv.telvy.core.ui.isRetryable
import tv.telvy.core.ui.localizedMessage
import tv.telvy.player.api.PlaybackProgress
import kotlin.math.roundToInt

/**
 * The focusable seek bar (§3.4): Left/Right start a seek gesture (progressive-seek §3.3: a tap seeks
 * ±[PlayerViewModel.SeekStep], a hold scrubs), a tap seeks to the fraction. Focus only changes the drawing (thicker
 * track, larger thumb); the bar keeps its bounds. Losing focus during a gesture commits it.
 */
@Composable
internal fun SeekBar(
    state: PlayerUiState,
    progress: State<PlaybackProgress>,
    actions: PlayerActions,
    onFocusChanged: (Boolean) -> Unit = {},
) {
    val vm = actions.viewModel
    val description = stringResource(Res.string.player_seek_bar)
    var focused by remember { mutableStateOf(false) }
    ScrubbedBar(
        progress,
        Modifier.fillMaxWidth().height(seekBarHeight()),
        label = { SeekPreviewLabel(state.chapters, progress) },
    ) {
        TimelineBar(
            state = state,
            progress = progress,
            modifier = Modifier
                .semantics { contentDescription = description }
                .testTag(PlayerTags.SEEK_BAR)
                .onFocusChanged {
                    if (focused && !it.isFocused) actions.onGestureFocusLost()
                    focused = it.isFocused
                    onFocusChanged(it.isFocused)
                }
                .onKeyEvent { event ->
                    val forward = when (event.key) {
                        Key.DirectionLeft -> false
                        Key.DirectionRight -> true
                        else -> return@onKeyEvent false
                    }
                    when (event.type) {
                        KeyEventType.KeyDown -> {
                            vm.onUserActivity()
                            actions.seekKeyDown(event.key, forward, flash = false)
                        }
                        KeyEventType.KeyUp -> actions.seekKeyUp(event.key)
                    }
                    true
                }
                .focusable(),
            onSeek = { fraction ->
                progress.value.duration?.let { vm.seekTo(it * fraction.toDouble()) }
                vm.onUserActivity()
            },
            active = focused,
            thumb = true,
        )
    }
}

/** [SeekBarHeight], × 1.25 on TV (§3.4). */
@Composable
private fun seekBarHeight(): Dp =
    if (LocalAdaptiveInfo.current.deviceType == DeviceType.Tv) SeekBarHeight * TvScale else SeekBarHeight

/**
 * Seek feedback while the overlay is hidden (§3.4): thin bar and time on the bottom scrim's strong end, with the
 * `SEEK_DELTA` pill during a seek gesture. Like the overlay it stays composed (tv-performance F4); [generation] > 0
 * starts its timeout once no gesture is active ([scrubbing], progressive-seek §3.4), and while not [shown] its host
 * hides it and it is no cue obstacle.
 */
@Suppress("LongParameterList")
@Composable
internal fun BoxScope.SeekFlash(
    state: PlayerUiState,
    progress: State<PlaybackProgress>,
    generation: Int,
    shown: Boolean,
    scrubbing: Boolean,
    obstacles: CueObstacles,
    onDone: () -> Unit,
) {
    LaunchedEffect(generation, scrubbing) {
        if (generation == 0 || scrubbing) return@LaunchedEffect
        delay(SeekFlashDuration)
        onDone()
    }
    val scrim = TelvyTheme.colors.scrim
    val band = remember(scrim) { Brush.verticalGradient(listOf(scrim.copy(alpha = 0f), scrim)) }
    Row(
        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .background(band)
            .padding(LocalAdaptiveInfo.current.contentPadding).padding(overlayInset())
            .then(if (shown) Modifier.cueObstacle(obstacles, CueObstacle.Bottom) else Modifier)
            .testTag(PlayerTags.SEEK_FLASH),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
    ) {
        ScrubbedBar(progress, Modifier.weight(1f).height(seekBarHeight())) {
            TimelineBar(state, progress, Modifier, onSeek = null)
        }
        TimeText(rememberPreviewProgress(progress), state.player.isLive)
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
            modifier = Modifier.align(Alignment.TopCenter).padding(padding).padding(overlayInset())
                .testTag(PlayerTags.SKIPPED),
        )
    }
    val shown = state.segmentPrompt != null || state.upNext != null
    Column(
        modifier = Modifier.align(Alignment.CenterEnd).padding(padding).padding(overlayInset())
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
                TelvyIcon(
                    TelvyIcon.SkipNext,
                    contentDescription = null,
                    size = 20.dp,
                    modifier = Modifier.testTag(PlayerTags.SKIP_ICON),
                )
                TelvyText(
                    stringResource(Res.string.player_skip_segment, segmentCategoryLabel(segment.category)),
                    style = TelvyTheme.typography.labelLarge,
                )
            }
        }
        state.upNext?.let { UpNextCard(it, vm) }
    }
}

/** The 3 dp gold countdown bar of Up next, filled to [fraction] in the draw phase (§3.6). */
@Composable
private fun CountdownBar(fraction: Float) {
    val track = TelvyTheme.colors.outlineStrong
    val bar = TelvyTheme.colors.primary
    val fill = fraction.coerceIn(0f, 1f)
    Box(
        Modifier.fillMaxWidth().height(CountdownBarHeight).testTag(PlayerTags.UP_NEXT_COUNTDOWN)
            .drawBehind {
                drawRect(track)
                drawRect(bar, size = Size(size.width * fill, size.height))
            },
    )
}

/** Up next (§3.6): thumbnail, label, gold countdown bar, branded title, Play now / Cancel. */
@Composable
internal fun UpNextCard(upNext: UpNext, vm: PlayerViewModel) {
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
        if (countdown != null) CountdownBar((countdown / PlayerViewModel.UpNextCountdown).toFloat())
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

/**
 * Inset of the overlay panels inside the safe area (player-overlay-restyle §3.3): none on TV, so the panels sit
 * exactly on the 48/27dp safe area; `spacing.m` on phone/desktop (unchanged).
 */
@Composable
@ReadOnlyComposable
internal fun overlayInset(): Dp =
    if (LocalAdaptiveInfo.current.deviceType == DeviceType.Tv) 0.dp else TelvyTheme.spacing.m
