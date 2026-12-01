package tv.telvy.feature.library

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyChip
import tv.telvy.core.designsystem.component.TelvyLoading
import tv.telvy.core.designsystem.component.TelvyMessage
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.focusBleed
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_cancel
import tv.telvy.core.resources.action_refresh
import tv.telvy.core.resources.library_channels
import tv.telvy.core.resources.library_clear_confirm
import tv.telvy.core.resources.library_clear_history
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
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.VideoCard
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry

/**
 * Library (library §3.5, §3.6): header, a row of section chips ended by Refresh, and the selected section's grid.
 * A chip selects its section on Enter/click only. Each section keeps its own grid state (scroll and focus).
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
) {
    val state by viewModel.state.collectAsState()
    val spacing = TelvyTheme.spacing
    Column(modifier.fillMaxSize().testTag(LibraryTags.SCREEN), verticalArrangement = Arrangement.spacedBy(spacing.m)) {
        Header(state, onSignIn)
        if (state.accountLoading) {
            TelvyLoading(Modifier.testTag(LibraryTags.LOADING))
            return@Column
        }
        Chips(state.selected, onSelect = viewModel::select, onRefresh = viewModel::refresh)
        val holder = rememberSaveableStateHolder()
        Box(Modifier.fillMaxSize().testTag(LibraryTags.CONTENT)) {
            val prompt = state.prompt
            if (prompt != null) {
                Prompt(prompt, state.selected, onSignIn)
            } else {
                holder.SaveableStateProvider(state.selected.name) {
                    SectionContent(state, viewModel, Callbacks(onOpenVideo, onOpenChannel, onOpenPlaylist))
                }
            }
        }
    }
}

private class Callbacks(
    val onOpenVideo: (VideoId) -> Unit,
    val onOpenChannel: (ChannelId) -> Unit,
    val onOpenPlaylist: (PlaylistId) -> Unit,
)

@Composable
private fun Header(state: LibraryUiState, onSignIn: () -> Unit) {
    val compact = LocalAdaptiveInfo.current.windowSizeClass.width == WindowWidthSizeClass.Compact
    val typography = TelvyTheme.typography
    Row(
        Modifier.fillMaxWidth(),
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
            account != null -> TelvyText(account.displayName, style = typography.labelLarge, maxLines = 1)
            else -> TelvyButton(onClick = onSignIn, modifier = Modifier.testTag(LibraryTags.HEADER_SIGN_IN)) {
                TelvyText(stringResource(Res.string.library_sign_in))
            }
        }
    }
}

@Composable
private fun Chips(selected: LibrarySection, onSelect: (LibrarySection) -> Unit, onRefresh: () -> Unit) {
    val info = LocalAdaptiveInfo.current
    val scrollable = info.windowSizeClass.width == WindowWidthSizeClass.Compact
    var initialFocusDone by rememberSaveable { mutableStateOf(info.deviceType == DeviceType.Phone) }
    val requester = remember { FocusRequester() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(LibraryTags.CHIPS)
            .then(
                if (scrollable) {
                    Modifier.focusBleed(horizontal = true).horizontalScroll(rememberScrollState())
                        .padding(horizontal = FocusBleed)
                } else {
                    Modifier
                },
            )
            .dpadFocusGroup(restoreFocus = true),
        horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LibrarySection.entries.forEach { section ->
            val isSelected = section == selected
            TelvyChip(
                label = stringResource(section.title),
                selected = isSelected,
                onClick = { onSelect(section) },
                modifier = Modifier.testTag(LibraryTags.chip(section))
                    .then(if (isSelected && !initialFocusDone) Modifier.initialFocus(requester) else Modifier)
                    .onFocusChanged { if (it.isFocused) initialFocusDone = true },
            )
        }
        TelvyButton(
            onClick = onRefresh,
            style = TelvyButtonStyle.Secondary,
            modifier = Modifier.testTag(LibraryTags.REFRESH),
        ) {
            TelvyText(stringResource(Res.string.action_refresh))
        }
    }
}

@Composable
private fun Prompt(prompt: SignInPrompt, section: LibrarySection, onSignIn: () -> Unit) {
    val text = when (prompt) {
        SignInPrompt.SignIn -> stringResource(section.signInPrompt)
        SignInPrompt.SignInAgain -> stringResource(Res.string.library_sign_in_again)
        SignInPrompt.StorageUnavailable -> stringResource(Res.string.library_storage_unavailable)
    }
    val canSignIn = prompt != SignInPrompt.StorageUnavailable
    TelvyMessage(
        text = text,
        modifier = Modifier.testTag(LibraryTags.PROMPT),
        actionLabel = if (canSignIn) stringResource(Res.string.library_sign_in) else null,
        onAction = if (canSignIn) onSignIn else null,
    )
}

@Composable
private fun SectionContent(state: LibraryUiState, viewModel: LibraryViewModel, callbacks: Callbacks) {
    val section = state.selected
    val feed = state.feeds[section] ?: PagedList.initial()
    val error = feed.error
    Column(Modifier.fillMaxSize().testTag(LibraryTags.section(section))) {
        val clearable = section == LibrarySection.History && state.historySource == HistorySource.Local
        if (clearable && feed.items.isNotEmpty()) ClearHistory(state.confirmingClear, viewModel)
        when {
            feed.items.isEmpty() && error != null && section != LibrarySection.Subscriptions ->
                ErrorState(error, onRetry = viewModel::retry, modifier = Modifier.testTag(LibraryTags.ERROR))
            feed.items.isEmpty() && feed.endReached && section != LibrarySection.Subscriptions ->
                Empty(section)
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
        if (emptyFeed) {
            Empty(section)
        } else {
            ContentGrid(
                state = feed,
                key = { it.item.key() },
                onLoadMore = viewModel::loadMore,
                onRetry = viewModel::retry,
                modifier = Modifier.fillMaxSize().testTag(LibraryTags.grid(section)),
            ) { entry -> Entry(entry, callbacks) }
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
        modifier = Modifier.testTag(LibraryTags.CHANNELS),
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
private fun Entry(entry: FeedEntry, callbacks: Callbacks) {
    when (val item = entry.item) {
        is ContentItem.VideoItem -> VideoCard(
            video = item.video,
            onClick = { callbacks.onOpenVideo(item.video.id) },
            progress = entry.progress?.fraction,
            modifier = Modifier.testTag(LibraryTags.videoCard(item.video.id)),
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

@Composable
private fun ClearHistory(confirming: Boolean, viewModel: LibraryViewModel) {
    val spacing = TelvyTheme.spacing
    Row(
        Modifier.fillMaxWidth().dpadFocusGroup(restoreFocus = false),
        horizontalArrangement = Arrangement.spacedBy(spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!confirming) {
            TelvyButton(
                onClick = viewModel::requestClearHistory,
                style = TelvyButtonStyle.Secondary,
                modifier = Modifier.testTag(LibraryTags.CLEAR),
            ) { TelvyText(stringResource(Res.string.library_clear_history)) }
        } else {
            TelvyText(stringResource(Res.string.library_clear_question))
            TelvyButton(
                onClick = viewModel::confirmClearHistory,
                modifier = Modifier.testTag(LibraryTags.CLEAR_CONFIRM),
            ) { TelvyText(stringResource(Res.string.library_clear_confirm)) }
            TelvyButton(
                onClick = viewModel::cancelClearHistory,
                style = TelvyButtonStyle.Secondary,
                modifier = Modifier.testTag(LibraryTags.CLEAR_CANCEL),
            ) { TelvyText(stringResource(Res.string.action_cancel)) }
        }
    }
}

@Composable
private fun Empty(section: LibrarySection) {
    EmptyState(
        text = stringResource(section.empty),
        modifier = Modifier.testTag(LibraryTags.EMPTY),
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
