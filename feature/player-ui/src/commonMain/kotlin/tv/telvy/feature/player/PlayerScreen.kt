package tv.telvy.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyLoading
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.player_resumed_at
import tv.telvy.core.ui.TelvyFormat
import tv.telvy.core.ui.component.LocalModalOpen
import tv.telvy.core.ui.component.ScreenBackHandler
import tv.telvy.player.api.PlaybackProgress
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.ui.ScaleMode
import tv.telvy.player.api.ui.VideoSurfaceRenderer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Full-window player (features-public §3.7). [onOpenDetails] is non-null on TV only (§3.1): the overlay's Details
 * button pauses first. [pictureInPicture] and [fullscreen] come from the bound [PlayerEngine]; their buttons are
 * shown only when non-null (and, for PiP, supported). [castButton] (remote-sender §3.8, phones only) is placed in the
 * Phone top bar before Settings; it gets the current [CastContext] on demand (position read when called).
 */
@Suppress("LongParameterList", "LongMethod")
@Composable
public fun PlayerScreen(
    viewModel: PlayerViewModel,
    surfaceRenderer: VideoSurfaceRenderer,
    onNavigate: (PlayerRoute) -> Unit,
    onOpenChannel: (ChannelId) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenDetails: ((VideoId) -> Unit)? = null,
    pictureInPicture: PictureInPictureControl? = null,
    fullscreen: FullscreenControl? = null,
    castButton: (@Composable (castContext: () -> CastContext) -> Unit)? = null,
) {
    val stateHolder = viewModel.state.collectAsState()
    val state by stateHolder
    val navigate by rememberUpdatedState(onNavigate)
    LaunchedEffect(viewModel) { viewModel.navigateTo.collect { navigate(it) } }
    // remote-control §3.7 (AC-48): remote commands reach this player only while its route is the visible entry
    // (STARTED; an entry covered by another one is CREATED). Not RESUMED: an unfocused Desktop window is only STARTED.
    LifecycleStartEffect(viewModel) {
        viewModel.setRemoteTargetActive(true)
        onStopOrDispose { viewModel.setRemoteTargetActive(false) }
    }
    val isFullscreen = fullscreen?.isFullscreen?.collectAsState()
    val rootFocus = remember { FocusRequester() }
    val playPauseFocus = remember { FocusRequester() }
    var seekFlash by remember { mutableIntStateOf(0) }
    val actions = remember(viewModel, fullscreen) {
        PlayerActions(viewModel, fullscreen) { seekFlash++ }
    }
    actions.onBack = onBack
    val keys = remember(actions) { PlayerKeyHandler(stateHolder, actions) }
    val scrub = viewModel.scrub.collectAsState()
    val storyboard = viewModel.storyboard.collectAsState()
    // Changes twice per gesture (start, end); the ticks are read only by the bar containers' leaves (§3.8).
    val scrubbing by remember(scrub) { derivedStateOf { scrub.value != null } }
    // §3.7.4 Back order for a Back that never arrives as a key event (Android 16+): cancel a seek gesture (progressive-
    // seek §3.3 rule 5) → close menu → hide overlay → leave fullscreen; with none of them pending the NavHost pops.
    ScreenBackHandler(enabled = keys.hasBackStep(state, isFullscreen?.value == true, scrubbing), onBack = keys::onBack)
    val resumedMessage = rememberResumedMessage(state.resumedFrom)
    val progress = rememberShownProgress(viewModel.progress) { stateHolder.value.overlayVisible }
    val flashProgress = rememberShownProgress(viewModel.progress) { !stateHolder.value.overlayVisible && seekFlash > 0 }
    val overlayScrub = rememberShownScrub(scrub) { stateHolder.value.overlayVisible }
    val flashScrub = rememberShownScrub(scrub) { !stateHolder.value.overlayVisible && seekFlash > 0 }
    // progressive-seek §3.3 rule 6: a modal taking over cancels the gesture; losing the window commits it (Desktop
    // may never deliver the KeyUp).
    val modals = LocalModalOpen.current
    actions.modalOpen = { modals.isOpen }
    LaunchedEffect(actions, modals) { snapshotFlow { modals.isOpen }.collect { if (it) actions.cancelGesture() } }
    val window = LocalWindowInfo.current
    LaunchedEffect(actions, keys, window) {
        snapshotFlow { window.isWindowFocused }.collect {
            if (!it) {
                actions.onWindowFocusLost()
                keys.onWindowFocusLost()
            }
        }
    }

    // The root's preview handler sees every key first, in every state. When the overlay opens, play/pause takes focus
    // (TV remote first). A hide leaves focus where it is (tv-performance F4): the hidden overlay is not placed, so
    // moving focus out of it would only run an invisible focus-ring animation, i.e. frames drawn over the video.
    // With nothing in the player focused (or on an error), the root takes focus.
    val playerHasFocus = remember { BooleanArray(2) }
    LaunchedEffect(state.overlayVisible, state.menu, state.error) {
        // After (re-)entering composition the targets attach only once this frame is applied.
        withFrameNanos { }
        when {
            state.error != null -> rootFocus.requestFocus()
            state.overlayVisible && state.menu == null ->
                runCatching { playPauseFocus.requestFocus() }.onFailure { rootFocus.requestFocus() }
            !state.overlayVisible && !playerHasFocus[0] -> rootFocus.requestFocus()
        }
    }

    CompositionLocalProvider(LocalSeekStoryboard provides storyboard) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color.Black)
                .testTag(PlayerTags.ROOT)
                .onPreviewKeyEvent(keys::onKeyEvent)
                .onFocusChanged {
                    playerHasFocus[0] = it.hasFocus
                    // Focus moved from the root to another element of the player (or away): commit (§3.3 rule 6).
                    if (playerHasFocus[1] && !it.isFocused) actions.onGestureFocusLost()
                    playerHasFocus[1] = it.isFocused
                }
                .focusRequester(rootFocus)
                .focusable()
                .pointerInput(actions) { detectPlayerTaps(stateHolder, actions) }
                .pointerInput(actions) { detectMouseMoves(actions) },
        ) {
            surfaceRenderer.VideoSurface(viewModel.controller, Modifier.fillMaxSize(), ScaleMode.Fit)
            val error = state.error
            if (error != null) {
                ErrorOverlay(error, viewModel::retry, onBack)
            } else {
                PlayingLayers(
                    state = state,
                    progress = progress,
                    flashProgress = flashProgress,
                    overlayScrub = overlayScrub,
                    flashScrub = flashScrub,
                    scrubbing = scrubbing,
                    actions = actions,
                    playPauseFocus = playPauseFocus,
                    seekFlash = seekFlash,
                    onSeekFlashDone = { seekFlash = 0 },
                    onOpenChannel = onOpenChannel,
                    onOpenDetails = onOpenDetails,
                    pictureInPicture = pictureInPicture?.takeIf { it.isSupported },
                    fullscreen = fullscreen,
                    isFullscreen = isFullscreen?.value == true,
                    resumedMessage = resumedMessage,
                    castButton = castButton?.let { slot -> { slot(viewModel::castContext) } },
                )
            }
        }
    }
}

/**
 * The "Resumed at" message: shown once per screen (saved across recomposition and back-stack returns) when playback
 * starts from a resume position, for [ResumedMessageDuration]; hidden at once by "Start over".
 */
@Composable
private fun rememberResumedMessage(resumedFrom: Duration?): Duration? {
    var message by remember { mutableStateOf<Duration?>(null) }
    var shown by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(resumedFrom) {
        if (resumedFrom == null) {
            message = null
        } else if (!shown) {
            shown = true
            message = resumedFrom
            delay(ResumedMessageDuration)
            message = null
        }
    }
    return message
}

/** Everything above the video while there is no error: loading, cues, overlay, prompts and menus. */
@Suppress("LongParameterList")
@Composable
private fun BoxScope.PlayingLayers(
    state: PlayerUiState,
    progress: State<PlaybackProgress>,
    flashProgress: State<PlaybackProgress>,
    overlayScrub: State<SeekScrub?>,
    flashScrub: State<SeekScrub?>,
    scrubbing: Boolean,
    actions: PlayerActions,
    playPauseFocus: FocusRequester,
    seekFlash: Int,
    onSeekFlashDone: () -> Unit,
    onOpenChannel: (ChannelId) -> Unit,
    onOpenDetails: ((VideoId) -> Unit)?,
    pictureInPicture: PictureInPictureControl?,
    fullscreen: FullscreenControl?,
    isFullscreen: Boolean,
    resumedMessage: Duration?,
    castButton: (@Composable () -> Unit)?,
) {
    val status = state.player.status
    val loading = state.isResolving || status == PlaybackStatus.Loading || status == PlaybackStatus.Buffering
    val obstacles = remember { CueObstacles() }
    if (loading) TelvyLoading(Modifier.testTag(PlayerTags.LOADING))
    // tv-performance F4 (AC-21): the seek flash and the overlay stay composed. Hidden, each is neither measured,
    // placed nor drawn and has no semantics (so no focusable node). The overlay's state ignores the visibility flag,
    // so showing and hiding it relayouts its host only and recomposes nothing inside it.
    val visible = state.overlayVisible
    SideEffect { obstacles.overlayShown = visible }
    val overlayState = rememberEqual(state.copy(overlayVisible = true))
    val flashShown = !visible && seekFlash > 0
    Box(Modifier.matchParentSize().then(if (flashShown) Modifier else HiddenOverlay)) {
        CompositionLocalProvider(LocalSeekScrub provides flashScrub) {
            SeekFlash(overlayState, flashProgress, seekFlash, flashShown, scrubbing, obstacles, onSeekFlashDone)
        }
    }
    val castSlot by rememberUpdatedState(castButton)
    val hasCast = castButton != null
    val hooks = remember(onOpenChannel, onOpenDetails, pictureInPicture, fullscreen, isFullscreen, hasCast) {
        val cast: (@Composable () -> Unit)? = if (hasCast) ({ castSlot?.invoke() }) else null
        OverlayHooks(onOpenChannel, onOpenDetails, pictureInPicture, fullscreen, isFullscreen, cast)
    }
    Box(Modifier.matchParentSize().then(if (visible) Modifier else HiddenOverlay)) {
        CompositionLocalProvider(LocalSeekScrub provides overlayScrub) {
            Overlay(
                state = overlayState,
                progress = progress,
                actions = actions,
                playPauseFocus = playPauseFocus,
                hooks = hooks,
                obstacles = obstacles,
            )
        }
    }
    resumedMessage?.let { ResumedMessage(it) }
    SidePrompts(state, actions, obstacles)
    state.menu?.let { menu ->
        PlayerMenuPanel(
            state = state,
            menu = menu,
            actions = actions,
            asBottomSheet = LocalAdaptiveInfo.current.deviceType == DeviceType.Phone,
            obstacles = obstacles,
        )
    }
    // Last, so it is never drawn under a panel; its placement keeps it clear of all of them (§3.9).
    Cues(state, obstacles)
}

/** Returns the instance first remembered for a [value] equal to this one, so an equal value skips its readers. */
@Composable
private fun <T> rememberEqual(value: T): T {
    val held = remember { arrayOf<Any?>(value) }
    if (held[0] != value) held[0] = value
    @Suppress("UNCHECKED_CAST")
    return held[0] as T
}

/** The hidden overlay: no semantics, and its content is neither measured nor placed (so not drawn or focusable). */
internal val HiddenOverlay = Modifier.clearAndSetSemantics {}.layout { _, constraints ->
    layout(constraints.minWidth, constraints.minHeight) {}
}

/** The transient "Resumed at m:ss" message (library §3.7 step 3), as a toast (player-overlay-restyle §3.5). */
@Composable
private fun BoxScope.ResumedMessage(position: Duration) {
    PlayerToast(
        text = stringResource(Res.string.player_resumed_at, TelvyFormat.duration(position)),
        modifier = Modifier.align(Alignment.TopCenter).padding(LocalAdaptiveInfo.current.contentPadding)
            .padding(TelvyTheme.spacing.m)
            .testTag(PlayerTags.RESUMED),
    )
}

/** User-facing actions; every one counts as user activity (§3.7.4). */
internal class PlayerActions(
    val viewModel: PlayerViewModel,
    val fullscreen: FullscreenControl?,
    val onSeekFlash: () -> Unit,
) {
    var onBack: () -> Unit = {}

    /** True while a dialog, sheet or the pairing prompt is shown (`LocalModalOpen`). */
    var modalOpen: () -> Boolean = { false }

    /** Seek keys currently down (a KeyDown of one of them is an auto-repeat) and the gesture's latest key. */
    private val seekKeysDown = mutableSetOf<Key>()
    private var gestureKey: Key? = null

    fun activity() = viewModel.onUserActivity()

    fun withActivity(block: () -> Unit): () -> Unit = {
        viewModel.onUserActivity()
        block()
    }

    fun seekHidden(forward: Boolean) {
        viewModel.seekBy(if (forward) PlayerViewModel.SeekStep else -PlayerViewModel.SeekStep)
        onSeekFlash()
    }

    /**
     * A seek key went down (progressive-seek §3.3): starts or turns the gesture; an auto-repeat is ignored. [flash]
     * shows `SEEK_FLASH` (the hidden-overlay inputs).
     */
    fun seekKeyDown(key: Key, forward: Boolean, flash: Boolean = true) {
        if (!seekKeysDown.add(key)) return
        gestureKey = key
        viewModel.seekPress(forward)
        if (flash) onSeekFlash()
    }

    /** A key went up: commits when it is the gesture's latest key. True when it was a seek key (consume it). */
    fun seekKeyUp(key: Key): Boolean {
        if (!seekKeysDown.remove(key)) return false
        if (gestureKey == key) commitGesture()
        return true
    }

    /** Commits the gesture as on release; the keys still down then do nothing until they are pressed again. */
    fun commitGesture() {
        gestureKey = null
        viewModel.seekRelease()
    }

    fun cancelGesture() = viewModel.cancelScrub()

    /** Focus left the gesture's element: commit, unless a modal took it (then the user chose no target). */
    fun onGestureFocusLost() {
        if (viewModel.scrub.value == null) return
        if (modalOpen()) cancelGesture() else commitGesture()
    }

    /** The window lost focus: commit, and forget the keys (their KeyUp may never arrive). */
    fun onWindowFocusLost() {
        if (viewModel.scrub.value != null && !modalOpen()) commitGesture()
        seekKeysDown.clear()
        gestureKey = null
    }

    fun toggleFullscreen() {
        val control = fullscreen ?: return
        control.setFullscreen(!control.isFullscreen.value)
    }
}

/** Key table of §3.7.4. Consumes only the keys in the table (and their KeyUp), so others reach the FocusSystem. */
internal class PlayerKeyHandler(private val state: State<PlayerUiState>, private val actions: PlayerActions) {
    private val consumedDown = mutableSetOf<Key>()

    /**
     * A Back press cancelled a seek gesture on its KeyDown (progressive-seek §3.3 rule 5): the rest of that press (its
     * KeyUp, or the platform Back an Android 16+ device delivers between KeyDown and KeyUp) does nothing else. State,
     * so the screen's Back step stays enabled until the press is over.
     */
    private var backCancelled by mutableStateOf(false)

    /**
     * Back/`Esc` act on KeyUp after this handler saw the matching KeyDown, so a held key (remote auto-repeat sends
     * repeated KeyDowns) leaves the player once instead of walking the back stack (§3.7.4).
     */
    fun onKeyEvent(event: KeyEvent): Boolean = when (event.type) {
        KeyEventType.KeyDown -> when {
            event.key.isBackKey() -> {
                if (consumedDown.add(event.key) && actions.viewModel.scrub.value != null) {
                    actions.cancelGesture()
                    backCancelled = true
                }
                true
            }
            else -> onKeyDown(event.key).also { if (it) consumedDown += event.key }
        }
        KeyEventType.KeyUp -> {
            val down = consumedDown.remove(event.key)
            if (down && event.key.isBackKey()) {
                if (backCancelled) backCancelled = false else onBackKey(state.value)
            }
            actions.seekKeyUp(event.key) || down
        }
        else -> false
    }

    private fun Key.isBackKey(): Boolean = this == Key.Back || this == Key.Escape

    /**
     * The window lost focus (#87 follow-up): the KeyUp of a Back press that cancelled a gesture may never arrive, so
     * forget that press; otherwise the screen's Back step would stay enabled and swallow the next platform Back.
     */
    fun onWindowFocusLost() {
        backCancelled = false
        consumedDown.removeAll { it.isBackKey() }
    }

    /**
     * True when Back would act inside the player (seek gesture, menu, overlay, fullscreen) instead of leaving it.
     * [scrubbing]: a seek gesture is active.
     */
    fun hasBackStep(s: PlayerUiState, isFullscreen: Boolean, scrubbing: Boolean = false): Boolean =
        scrubbing || backCancelled || s.menu != null || (s.overlayVisible && s.error == null) || isFullscreen

    /**
     * A platform Back that did not arrive as a key event: the same order as Back/`Esc` (§3.7.4). An active seek
     * gesture is only cancelled (progressive-seek §3.3 rule 5); the same press's KeyDown having done so already, it
     * does nothing.
     */
    fun onBack() {
        when {
            backCancelled -> backCancelled = false
            actions.viewModel.scrub.value != null -> actions.cancelGesture()
            else -> onBackKey(state.value)
        }
    }

    @Suppress("CyclomaticComplexMethod", "ReturnCount")
    private fun onKeyDown(key: Key): Boolean {
        val s = state.value
        val vm = actions.viewModel
        val menuOpen = s.menu != null
        // progressive-seek §3.3 rule 5: any other key of the table commits the gesture first, then acts as usual.
        if (key in CommitKeys && vm.scrub.value != null) actions.commitGesture()
        when (key) {
            Key.MediaPlayPause, Key.Spacebar, Key.K -> {
                vm.onUserActivity()
                vm.togglePlayPause()
                return true
            }
            Key.MediaPlay -> {
                if (!s.player.playWhenReady || s.player.status == PlaybackStatus.Ended) vm.togglePlayPause()
                return true
            }
            Key.MediaPause -> {
                vm.pause()
                return true
            }
        }
        if (menuOpen) {
            vm.onUserActivity()
            return false
        }
        when (key) {
            Key.MediaFastForward, Key.L -> {
                actions.seekKeyDown(key, forward = true)
                return true
            }
            Key.MediaRewind, Key.J -> {
                actions.seekKeyDown(key, forward = false)
                return true
            }
            Key.MediaNext -> {
                if (s.hasNext) vm.playUpNext()
                return true
            }
            Key.F -> if (actions.fullscreen != null) {
                actions.toggleFullscreen()
                return true
            }
        }
        if (s.error != null) return false
        if (!s.overlayVisible) {
            // Focus may stay on a control of the hidden (still composed) overlay after a hide (AC-21), so this
            // branch must keep consuming every key that can activate or move from it: D-pad, Center, Enter (here)
            // and Space (above). A key added to the overlay later must be consumed here too, or it would act on an
            // invisible control.
            when (key) {
                Key.DirectionLeft -> actions.seekKeyDown(key, forward = false)
                Key.DirectionRight -> actions.seekKeyDown(key, forward = true)
                Key.DirectionUp, Key.DirectionDown, Key.DirectionCenter, Key.Enter, Key.NumPadEnter ->
                    vm.onUserActivity()
                else -> return false
            }
            return true
        }
        vm.onUserActivity()
        return false
    }

    private fun onBackKey(s: PlayerUiState) {
        val vm = actions.viewModel
        val fullscreen = actions.fullscreen
        when {
            s.menu != null && s.menu != PlayerMenu.Main -> vm.openMenu(PlayerMenu.Main)
            s.menu != null -> vm.closeMenu()
            s.overlayVisible && s.error == null -> vm.hideOverlay()
            fullscreen?.isFullscreen?.value == true -> fullscreen.setFullscreen(false)
            else -> actions.onBack()
        }
    }
}

private suspend fun PointerInputScope.detectPlayerTaps(
    state: State<PlayerUiState>,
    actions: PlayerActions,
) {
    detectTapGestures(
        onTap = {
            val s = state.value
            val vm = actions.viewModel
            when {
                s.menu != null -> vm.closeMenu()
                s.overlayVisible -> vm.hideOverlay()
                else -> vm.onUserActivity()
            }
        },
        onDoubleTap = { offset ->
            val third = size.width / SeekZones
            when {
                offset.x < third -> actions.seekHidden(forward = false)
                offset.x > size.width - third -> actions.seekHidden(forward = true)
            }
        },
    )
}

private suspend fun PointerInputScope.detectMouseMoves(actions: PlayerActions) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type == PointerEventType.Move && event.changes.any { it.type == PointerType.Mouse }) {
                actions.activity()
            }
        }
    }
}

/** Keys of the §3.7.4 table that commit an active seek gesture before acting (progressive-seek §3.3 rule 5). */
private val CommitKeys = setOf(
    Key.MediaPlayPause, Key.Spacebar, Key.K, Key.MediaPlay, Key.MediaPause, Key.MediaNext, Key.F,
    Key.DirectionUp, Key.DirectionDown, Key.DirectionCenter, Key.Enter, Key.NumPadEnter,
)

internal object PlayerTags {
    const val ROOT = "player_root"
    const val LOADING = "player_loading"
    const val OVERLAY = "player_overlay"
    const val OVERLAY_TOP = "player_overlay_top"
    const val CONTROLS = "player_controls"
    const val PLAY_PAUSE = "player_play_pause"
    const val REPLAY = "player_replay"
    const val FORWARD = "player_forward"
    const val NEXT = "player_next"
    const val DETAILS = "player_details"
    const val SETTINGS = "player_settings"
    const val CAST = "player_cast"
    const val SUBTITLES = "player_subtitles"
    const val TITLE = "player_title"
    const val VIEWS = "player_views"
    const val PIP = "player_pip"
    const val FULLSCREEN = "player_fullscreen"
    const val CHANNEL = "player_channel"
    const val LIVE = "player_live"
    const val SEEK_BAR = "player_seek_bar"
    const val SEEK_FLASH = "player_seek_flash"
    const val SEEK_DELTA = "player_seek_delta"
    const val SEEK_THUMBNAIL = "player_seek_thumbnail"
    const val SEEK_PREVIEW_TIME = "player_seek_preview_time"
    const val TIME = "player_time"
    const val CUES = "player_cues"
    const val SKIP = "player_skip"
    const val SKIPPED = "player_skipped"
    const val START_OVER = "player_start_over"
    const val RESUMED = "player_resumed"
    const val UP_NEXT = "player_up_next"
    const val UP_NEXT_PLAY = "player_up_next_play"
    const val ERROR = "player_error"
    const val RETRY = "player_retry"
    const val BACK = "player_back"
    const val MENU_PANEL = "player_menu_panel"
    const val MENU_SHEET = "player_menu_sheet"
    const val CHAPTER_TITLE = "player_chapter_title"
    const val MENU_BACK = "player_menu_back"
    const val KEY_HINTS = "player_key_hints"

    /**
     * Test hooks on non-interactive parts (player-overlay-restyle §3.10): the chapter/time line, the Skip icon, the ✓
     * of a menu row and the Up next thumbnail and countdown bar.
     */
    const val TIME_LINE = "player_time_line"
    const val SKIP_ICON = "player_skip_icon"
    const val MENU_CHECK = "player_menu_check"
    const val UP_NEXT_THUMBNAIL = "player_up_next_thumbnail"
    const val UP_NEXT_COUNTDOWN = "player_up_next_countdown"

    fun menuEntry(index: Int): String = "player_menu_entry_$index"
}

internal const val MaxCueLines = 3
internal const val SeekZones = 3
internal val SeekBarHeight = 24.dp
internal val CuePadding = 32.dp
internal val MenuWidth = 360.dp
internal val UpNextWidth = 320.dp
internal val CountdownBarHeight = 3.dp
internal const val ThumbnailRatio = 16f / 9f

/** TV scale of base sizes that do not come from tokens (seek bar height, menu row height; §3.3). */
internal const val TvScale = 1.25f
internal val SeekFlashDuration = 1500.milliseconds
internal val ResumedMessageDuration = 3.seconds
