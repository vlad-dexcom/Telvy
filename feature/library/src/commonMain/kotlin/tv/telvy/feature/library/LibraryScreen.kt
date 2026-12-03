@file:Suppress("TooManyFunctions") // One small composable per screen part (library §3.6, screens-restyle §3.8).

package tv.telvy.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass
import tv.telvy.core.designsystem.adaptive.safeContentPadding
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.scrollerChrome
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_cancel
import tv.telvy.core.resources.action_refresh
import tv.telvy.core.resources.library_channels
import tv.telvy.core.resources.library_clear_confirm
import tv.telvy.core.resources.library_clear_history
import tv.telvy.core.resources.library_clear_history_title
import tv.telvy.core.resources.library_clear_question
import tv.telvy.core.resources.library_empty_history
import tv.telvy.core.resources.library_empty_liked
import tv.telvy.core.resources.library_empty_subscriptions
import tv.telvy.core.resources.library_empty_watch_later
import tv.telvy.core.resources.library_section_history
import tv.telvy.core.resources.library_section_liked
import tv.telvy.core.resources.library_section_subscriptions
import tv.telvy.core.resources.library_section_watch_later
import tv.telvy.core.resources.library_sign_in
import tv.telvy.core.resources.library_sign_in_again
import tv.telvy.core.resources.library_sign_in_prompt_history
import tv.telvy.core.resources.library_sign_in_prompt_liked
import tv.telvy.core.resources.library_sign_in_prompt_subscriptions
import tv.telvy.core.resources.library_sign_in_prompt_watch_later
import tv.telvy.core.resources.library_storage_unavailable
import tv.telvy.core.resources.library_title
import tv.telvy.core.ui.CardKind
import tv.telvy.core.ui.ChannelCard
import tv.telvy.core.ui.ContentGrid
import tv.telvy.core.ui.ContentRow
import tv.telvy.core.ui.EmptyState
import tv.telvy.core.ui.ErrorState
import tv.telvy.core.ui.PagedList
import tv.telvy.core.ui.PlaylistCard
import tv.telvy.core.ui.SkeletonRow
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.TelvyIconButton
import tv.telvy.core.ui.TelvyImage
import tv.telvy.core.ui.VideoCard
import tv.telvy.core.ui.component.CardMenu
import tv.telvy.core.ui.component.ChannelMenuHost
import tv.telvy.core.ui.component.ItemMenuAction
import tv.telvy.core.ui.component.LocalVideoMenuActions
import tv.telvy.core.ui.component.NoVideoMenuActions
import tv.telvy.core.ui.component.TelvyDialog
import tv.telvy.core.ui.component.TelvyDialogActions
import tv.telvy.core.ui.component.TelvyTabs
import tv.telvy.core.ui.component.TelvyTone
import tv.telvy.core.ui.component.VideoCardMenuOverlay
import tv.telvy.core.ui.component.videoCardMenu
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry

/**
 * Library (library §3.5, §3.6, screens-restyle §3.8): header, the section tabs ended by Refresh, and the selected
 * section's grid. A tab selects its section on Enter/click only. Each section keeps its own grid state (scroll and
 * focus). Clearing the local history asks through a dialog.
 */
@Suppress("LongParameterList") // Signature fixed by the spec (library §3.5).
@Composable
public fun LibraryScreen(
    viewModel: LibraryViewModel,
    onOpenVideo: (VideoId) -> Unit,
    onOpenChannel: (ChannelId) -> Unit,
    onOpenPlaylist: (PlaylistId) -> Unit,
    onSignIn: () -> Unit,
    modifier: Modifier = Modifier,
    /** remote-sender §3.8: extra video card menu entries (Play on TV, Add to TV queue); phones only. */
    videoMenuActions: (Video) -> List<ItemMenuAction> = NoVideoMenuActions,
): Unit = CompositionLocalProvider(LocalVideoMenuActions provides videoMenuActions) {
    val state by viewModel.state.collectAsState()
    val spacing = TelvyTheme.spacing
    val focus = remember { LibraryFocus() }
    // Edge to edge (designsystem-v2 §3.5a): the grid and rows run to the screen edges with the safe area as their
    // contentPadding; the title, tabs and states are padded.
    val safe = safeContentPadding
    val direction = LocalLayoutDirection.current
    val horizontal = Modifier.padding(
        start = safe.calculateStartPadding(direction),
        end = safe.calculateEndPadding(direction),
    )
    val menu = rememberSaveable(saver = CardMenu.Saver) { CardMenu() }
    Box(modifier.fillMaxSize().testTag(LibraryTags.SCREEN)) {
        Column(
            Modifier.fillMaxSize().padding(top = safe.calculateTopPadding()),
            verticalArrangement = Arrangement.spacedBy(spacing.m),
        ) {
            Header(state, onSignIn, horizontal)
            if (state.accountLoading) {
                SkeletonRow(CardKind.Video, horizontal.testTag(LibraryTags.LOADING))
                return@Column
            }
            // The tabs, the Clear history button and the channel row are drawn above the grid on an opaque backing:
            // the grid scrolls under them, never over them.
            Tabs(
                state.selected,
                focus,
                onSelect = viewModel::select,
                onRefresh = viewModel::refresh,
                Modifier.scrollerChrome().then(horizontal),
            )
            val holder = rememberSaveableStateHolder()
            Box(Modifier.fillMaxSize().testTag(LibraryTags.CONTENT)) {
                val prompt = state.prompt
                if (prompt != null) {
                    Prompt(prompt, state.selected, onSignIn, Modifier.padding(safe))
                } else {
                    holder.SaveableStateProvider(state.selected.name) {
                        SectionContent(
                            state,
                            viewModel,
                            Callbacks(onOpenVideo, onOpenChannel, onOpenPlaylist, menu),
                            focus,
                        )
                    }
                }
            }
        }
        LibraryCardMenu(state, viewModel, menu, onOpenChannel)
        if (state.confirmingClear) ClearHistoryDialog(viewModel, onConfirm = { focus.cleared = true })
        ClearHistoryFocusReturn(state.confirmingClear, focus)
    }
}

/** Focus targets the clear-history dialog returns to when it closes (screens-restyle §3.8, AC-43). */
private class LibraryFocus {
    val clear = FocusRequester()
    val selectedTab = FocusRequester()

    /** Set when Clear was confirmed: the button is about to disappear with the history. */
    var cleared = false
}

/**
 * When the dialog closes, focus goes back to **Clear history**; after a confirmed clear that button goes away with
 * the history, so focus goes to the selected History tab instead.
 */
@Composable
private fun ClearHistoryFocusReturn(confirming: Boolean, focus: LibraryFocus) {
    var wasConfirming by remember { mutableStateOf(false) }
    LaunchedEffect(confirming) {
        if (confirming) {
            wasConfirming = true
        } else if (wasConfirming) {
            wasConfirming = false
            withFrameNanos { }
            val target = if (focus.cleared) focus.selectedTab else focus.clear
            focus.cleared = false
            runCatching { target.requestFocus() }
        }
    }
}

private class Callbacks(
    val onOpenVideo: (VideoId) -> Unit,
    val onOpenChannel: (ChannelId) -> Unit,
    val onOpenPlaylist: (PlaylistId) -> Unit,
    /** The video cards' item menus (video-card-menu §3.3); the container is the section. */
    val menu: CardMenu,
)

/** The open video card menu of the selected section; a section change or reload without the item closes it. */
@Composable
private fun BoxScope.LibraryCardMenu(
    state: LibraryUiState,
    viewModel: LibraryViewModel,
    menu: CardMenu,
    onOpenChannel: (ChannelId) -> Unit,
) {
    val open = menu.open
    val video = open?.takeIf { it.container == state.selected.name && state.prompt == null }?.let { card ->
        state.feeds[state.selected]?.items?.firstNotNullOfOrNull { entry ->
            (entry.item as? ContentItem.VideoItem)?.video?.takeIf { it.id.value == card.video }
        }
    }
    VideoCardMenuOverlay(
        menu = menu,
        video = video,
        target = state.channelTarget,
        toOpen = state.channelToOpen,
        host = viewModel,
        onOpenChannel = onOpenChannel,
    )
}

@Composable
private fun Header(state: LibraryUiState, onSignIn: () -> Unit, modifier: Modifier) {
    val compact = LocalAdaptiveInfo.current.windowSizeClass.width == WindowWidthSizeClass.Compact
    val typography = TelvyTheme.typography
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TelvyText(
            stringResource(Res.string.library_title),
            style = if (compact) typography.titleMedium else typography.titleLarge,
            modifier = Modifier.weight(1f),
        )
        val account = state.account
        when {
            state.accountLoading -> Unit
            account != null -> Row(
                horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (account.avatar.isNotEmpty()) {
                    TelvyImage(
                        account.avatar,
                        contentDescription = null,
                        modifier = Modifier.size(TelvyTheme.spacing.xl),
                        shape = CircleShape,
                    )
                }
                TelvyText(account.displayName, style = typography.labelLarge, maxLines = 1)
            }
            else -> TelvyButton(onClick = onSignIn, modifier = Modifier.testTag(LibraryTags.HEADER_SIGN_IN)) {
                TelvyText(stringResource(Res.string.library_sign_in))
            }
        }
    }
}

/**
 * Sections as [TelvyTabs] (screens-restyle §3.8) ended by the Refresh icon button. Selection on Enter/click only; the
 * selected tab gets the initial focus once on TV/Desktop (not again after returning from a detail route, whose
 * content restores its own focus).
 */
@Composable
private fun Tabs(
    selected: LibrarySection,
    focus: LibraryFocus,
    onSelect: (LibrarySection) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier,
) {
    val info = LocalAdaptiveInfo.current
    var initialFocusDone by rememberSaveable { mutableStateOf(info.deviceType == DeviceType.Phone) }
    TelvyTabs(
        tabs = LibrarySection.entries,
        selected = selected,
        onSelect = onSelect,
        label = { stringResource(it.title) },
        modifier = modifier.fillMaxWidth().testTag(LibraryTags.CHIPS),
        tabModifier = { section ->
            Modifier.testTag(LibraryTags.chip(section))
                .then(if (section == selected) Modifier.focusRequester(focus.selectedTab) else Modifier)
                .onFocusChanged { if (it.isFocused) initialFocusDone = true }
        },
        focusSelectedOnStart = !initialFocusDone,
        trailing = {
            TelvyIconButton(
                icon = TelvyIcon.Refresh,
                contentDescription = stringResource(Res.string.action_refresh),
                onClick = onRefresh,
                modifier = Modifier.testTag(LibraryTags.REFRESH),
            )
        },
    )
}

@Composable
private fun Prompt(prompt: SignInPrompt, section: LibrarySection, onSignIn: () -> Unit, modifier: Modifier) {
    val text = when (prompt) {
        SignInPrompt.SignIn -> stringResource(section.signInPrompt)
        SignInPrompt.SignInAgain -> stringResource(Res.string.library_sign_in_again)
        SignInPrompt.StorageUnavailable -> stringResource(Res.string.library_storage_unavailable)
    }
    val canSignIn = prompt != SignInPrompt.StorageUnavailable
    EmptyState(
        text = text,
        modifier = modifier.testTag(LibraryTags.PROMPT),
        icon = TelvyIcon.Login,
        actionLabel = if (canSignIn) stringResource(Res.string.library_sign_in) else null,
        onAction = if (canSignIn) onSignIn else null,
    )
}

@Composable
private fun SectionContent(
    state: LibraryUiState,
    viewModel: LibraryViewModel,
    callbacks: Callbacks,
    focus: LibraryFocus,
) {
    val section = state.selected
    val feed = state.feeds[section] ?: PagedList.initial()
    val error = feed.error
    val safe = safeContentPadding
    val direction = LocalLayoutDirection.current
    // Non-grid content keeps the safe area at the sides and bottom; the grid takes it as contentPadding.
    val padded = Modifier.padding(
        start = safe.calculateStartPadding(direction),
        end = safe.calculateEndPadding(direction),
        bottom = safe.calculateBottomPadding(),
    )
    Column(Modifier.fillMaxSize().testTag(LibraryTags.section(section))) {
        val clearable = section == LibrarySection.History && state.historySource == HistorySource.Local
        if (clearable && feed.items.isNotEmpty()) {
            // A full-width group, so Down from any tab enters it (as the former in-place row did). spacing.m below
            // it keeps the button off the grid (screens-restyle §3.8).
            Row(
                Modifier.scrollerChrome().fillMaxWidth()
                    .padding(
                        start = safe.calculateStartPadding(direction),
                        end = safe.calculateEndPadding(direction),
                        bottom = TelvyTheme.spacing.m,
                    )
                    .dpadFocusGroup(restoreFocus = false),
            ) {
                TelvyButton(
                    onClick = viewModel::requestClearHistory,
                    style = TelvyButtonStyle.Secondary,
                    modifier = Modifier.testTag(LibraryTags.CLEAR).focusRequester(focus.clear),
                ) { TelvyText(stringResource(Res.string.library_clear_history)) }
            }
        }
        when {
            feed.items.isEmpty() && error != null && section != LibrarySection.Subscriptions ->
                ErrorState(error, onRetry = viewModel::retry, modifier = padded.testTag(LibraryTags.ERROR))
            feed.items.isEmpty() && feed.endReached && section != LibrarySection.Subscriptions ->
                Empty(section, padded)
            else -> Grid(state, feed, viewModel, callbacks)
        }
    }
}

/**
 * The section grid. On Subscriptions the channel row sits above the grid rather than in `ContentGrid.header`: D-pad
 * focus search does not enter a LazyRow nested in a LazyVerticalGrid item, so Down from the chips would skip it
 * (spec library §3.6, updated in the same PR).
 */
@Composable
private fun Grid(state: LibraryUiState, feed: PagedList<FeedEntry>, viewModel: LibraryViewModel, callbacks: Callbacks) {
    val section = state.selected
    val emptyFeed = feed.items.isEmpty() && feed.endReached && feed.error == null
    Column(Modifier.fillMaxSize()) {
        if (section == LibrarySection.Subscriptions) ChannelsRow(state, viewModel, callbacks)
        val safe = safeContentPadding
        val direction = LocalLayoutDirection.current
        val padding = PaddingValues(
            start = safe.calculateStartPadding(direction),
            end = safe.calculateEndPadding(direction),
            bottom = safe.calculateBottomPadding(),
        )
        if (emptyFeed) {
            Empty(section, Modifier.padding(padding))
        } else {
            ContentGrid(
                state = feed,
                key = { it.item.key() },
                onLoadMore = viewModel::loadMore,
                onRetry = viewModel::retry,
                modifier = Modifier.fillMaxSize().testTag(LibraryTags.grid(section)),
                contentPadding = padding,
            ) { entry ->
                Entry(entry, callbacks, viewModel, section, index = { feed.items.indexOfFirst { it === entry } })
            }
        }
    }
}

@Composable
private fun ChannelsRow(state: LibraryUiState, viewModel: LibraryViewModel, callbacks: Callbacks) {
    if (state.channels.items.isEmpty() && !state.channels.isLoading && state.channels.error == null) return
    ContentRow(
        title = stringResource(Res.string.library_channels),
        state = state.channels,
        key = { it.id },
        onLoadMore = viewModel::loadMoreChannels,
        onRetry = viewModel::retry,
        modifier = Modifier.scrollerChrome().testTag(LibraryTags.CHANNELS),
        skeleton = CardKind.Channel,
    ) { channel ->
        ChannelCard(
            channel,
            onClick = { callbacks.onOpenChannel(channel.id) },
            modifier = Modifier.testTag(LibraryTags.channelCard(channel.id)),
        )
    }
}

@Composable
private fun Entry(
    entry: FeedEntry,
    callbacks: Callbacks,
    host: ChannelMenuHost,
    section: LibrarySection,
    index: () -> Int,
) {
    when (val item = entry.item) {
        is ContentItem.VideoItem -> VideoCard(
            video = item.video,
            onClick = { callbacks.onOpenVideo(item.video.id) },
            progress = entry.progress?.fraction,
            modifier = Modifier.testTag(LibraryTags.videoCard(item.video.id))
                .videoCardMenu(callbacks.menu, host, section.name, item.video, index()),
        )
        is ContentItem.ChannelItem -> ChannelCard(
            item.channel,
            onClick = { callbacks.onOpenChannel(item.channel.id) },
            modifier = Modifier.testTag(LibraryTags.channelCard(item.channel.id)),
        )
        is ContentItem.PlaylistItem -> PlaylistCard(
            item.playlist,
            onClick = { callbacks.onOpenPlaylist(item.playlist.id) },
            modifier = Modifier.testTag(LibraryTags.playlistCard(item.playlist.id)),
        )
    }
}

/**
 * screens-restyle §3.8: "Clear history?" as a [TelvyDialog] over the library; **Cancel** has the default focus, the
 * destructive **Clear** uses the error tone; Cancel and Back cancel.
 */
@Composable
private fun ClearHistoryDialog(viewModel: LibraryViewModel, onConfirm: () -> Unit) {
    val cancel = remember { FocusRequester() }
    TelvyDialog(
        title = stringResource(Res.string.library_clear_history_title),
        defaultFocus = cancel,
        onDismissRequest = viewModel::cancelClearHistory,
        body = {
            TelvyText(
                stringResource(Res.string.library_clear_question),
                style = TelvyTheme.typography.bodyMedium,
                color = TelvyTheme.colors.onSurfaceVariant,
            )
        },
    ) {
        TelvyDialogActions(
            dismissLabel = stringResource(Res.string.action_cancel),
            onDismiss = viewModel::cancelClearHistory,
            dismissModifier = Modifier.testTag(LibraryTags.CLEAR_CANCEL).focusRequester(cancel),
            confirmLabel = stringResource(Res.string.library_clear_confirm),
            onConfirm = {
                onConfirm()
                viewModel.confirmClearHistory()
            },
            confirmModifier = Modifier.testTag(LibraryTags.CLEAR_CONFIRM),
            confirmTone = TelvyTone.Error,
        )
    }
}

@Composable
private fun Empty(section: LibrarySection, modifier: Modifier) {
    EmptyState(
        text = stringResource(section.empty),
        modifier = modifier.testTag(LibraryTags.EMPTY),
        icon = if (section == LibrarySection.History) TelvyIcon.History else TelvyIcon.Info,
    )
}

private val LibrarySection.title: StringResource
    get() = when (this) {
        LibrarySection.Subscriptions -> Res.string.library_section_subscriptions
        LibrarySection.History -> Res.string.library_section_history
        LibrarySection.WatchLater -> Res.string.library_section_watch_later
        LibrarySection.Liked -> Res.string.library_section_liked
    }

private val LibrarySection.signInPrompt: StringResource
    get() = when (this) {
        LibrarySection.Subscriptions -> Res.string.library_sign_in_prompt_subscriptions
        LibrarySection.History -> Res.string.library_sign_in_prompt_history
        LibrarySection.WatchLater -> Res.string.library_sign_in_prompt_watch_later
        LibrarySection.Liked -> Res.string.library_sign_in_prompt_liked
    }

private val LibrarySection.empty: StringResource
    get() = when (this) {
        LibrarySection.Subscriptions -> Res.string.library_empty_subscriptions
        LibrarySection.History -> Res.string.library_empty_history
        LibrarySection.WatchLater -> Res.string.library_empty_watch_later
        LibrarySection.Liked -> Res.string.library_empty_liked
    }

/** Test tags of the library screen nodes. */
internal object LibraryTags {
    const val SCREEN = "library_screen"
    const val LOADING = "library_loading"
    const val CONTENT = "library_content"
    const val CHIPS = "library_chips"
    const val REFRESH = "library_refresh"
    const val HEADER_SIGN_IN = "library_header_sign_in"
    const val PROMPT = "library_prompt"
    const val EMPTY = "library_empty"
    const val ERROR = "library_error"
    const val CHANNELS = "library_channels"
    const val CLEAR = "library_clear"
    const val CLEAR_CONFIRM = "library_clear_confirm"
    const val CLEAR_CANCEL = "library_clear_cancel"

    fun chip(section: LibrarySection): String = "library_chip_${section.name}"

    fun section(section: LibrarySection): String = "library_section_${section.name}"

    fun grid(section: LibrarySection): String = "library_grid_${section.name}"

    fun videoCard(id: VideoId): String = "library_video_${id.value}"

    fun channelCard(id: ChannelId): String = "library_channel_${id.value}"

    fun playlistCard(id: PlaylistId): String = "library_playlist_${id.value}"
}
