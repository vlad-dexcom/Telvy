package tv.telvy.feature.channel

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass
import tv.telvy.core.designsystem.component.TelvyChip
import tv.telvy.core.designsystem.component.TelvyLoading
import tv.telvy.core.designsystem.component.TelvyMessage
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.focusBleed
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.channel_no_tabs
import tv.telvy.core.resources.channel_tab_empty
import tv.telvy.core.resources.channel_tab_live
import tv.telvy.core.resources.channel_tab_playlists
import tv.telvy.core.resources.channel_tab_shorts
import tv.telvy.core.resources.channel_tab_videos
import tv.telvy.core.resources.channel_verified
import tv.telvy.core.resources.format_separated
import tv.telvy.core.ui.ContentGrid
import tv.telvy.core.ui.ErrorState
import tv.telvy.core.ui.LoadState
import tv.telvy.core.ui.PagedList
import tv.telvy.core.ui.PlaylistCard
import tv.telvy.core.ui.TelvyImage
import tv.telvy.core.ui.VideoCard
import tv.telvy.core.ui.subscriberCountText
import tv.telvy.data.youtube.api.ChannelDetails
import tv.telvy.data.youtube.api.ChannelTab
import tv.telvy.data.youtube.api.ContentItem

private const val BannerAspect = 6.2f
private val BannerHeight = 120.dp
private val AvatarSize = 72.dp
private const val DescriptionLines = 2

/**
 * Channel header (avatar, banner, handle, subscribers, verified, description) and Videos/Shorts/Live/Playlists tab
 * chips, each tab a paged grid (features-public §3.8, §3.9). Shorts are ordinary videos ([onOpenVideo]). There is no
 * subscribe control (signed-out, §2).
 */
@Composable
public fun ChannelScreen(
    viewModel: ChannelViewModel,
    onOpenVideo: (VideoId) -> Unit,
    onOpenPlaylist: (PlaylistId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    when (val header = state.header) {
        LoadState.Loading -> TelvyLoading(modifier.testTag(ChannelTags.Loading))
        is LoadState.Failed -> ErrorState(header.error, onRetry = viewModel::retry, modifier = modifier)
        is LoadState.Loaded -> ChannelContent(
            details = header.value,
            state = state,
            onSelectTab = viewModel::selectTab,
            onLoadMore = viewModel::loadMore,
            onRetry = viewModel::retry,
            onOpenVideo = onOpenVideo,
            onOpenPlaylist = onOpenPlaylist,
            modifier = modifier,
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun ChannelContent(
    details: ChannelDetails,
    state: ChannelUiState,
    onSelectTab: (ChannelTab) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onOpenVideo: (VideoId) -> Unit,
    onOpenPlaylist: (PlaylistId) -> Unit,
    modifier: Modifier,
) {
    val info = LocalAdaptiveInfo.current
    // Phone compact: the header and chips scroll away with the grid (collapsing header); elsewhere they stay on top.
    val compact = info.deviceType == DeviceType.Phone && info.windowSizeClass.width == WindowWidthSizeClass.Compact
    val tabs: @Composable () -> Unit = {
        TabChips(details.tabs, state.selectedTab, onSelectTab, focusOnStart = info.deviceType != DeviceType.Phone)
    }
    val header: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m)) {
            ChannelHeader(details, compact)
            tabs()
        }
    }
    // One saveable scope per tab: switching tabs keeps each tab's scroll position (AC-44).
    val holder = rememberSaveableStateHolder()
    val selected = state.selectedTab
    Box(modifier.fillMaxSize().padding(info.contentPadding)) {
        if (selected == null) {
            Column {
                header()
                TelvyMessage(stringResource(Res.string.channel_no_tabs))
            }
            return@Box
        }
        val paged = state.tabs[selected] ?: PagedList.initial()
        val grid: @Composable (Modifier, (@Composable () -> Unit)?) -> Unit = { gridModifier, gridHeader ->
            holder.SaveableStateProvider(selected.name) {
                TabGrid(selected, paged, onLoadMore, onRetry, onOpenVideo, onOpenPlaylist, gridModifier, gridHeader)
            }
        }
        if (compact) {
            grid(Modifier.fillMaxSize(), header)
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m)) {
                header()
                grid(Modifier.fillMaxWidth().weight(1f), null)
            }
        }
    }
}

@Composable
private fun ChannelHeader(details: ChannelDetails, compact: Boolean) {
    val spacing = TelvyTheme.spacing
    val typography = TelvyTheme.typography
    Column(Modifier.fillMaxWidth().testTag(ChannelTags.Header), verticalArrangement = Arrangement.spacedBy(spacing.s)) {
        if (details.banners.isNotEmpty()) {
            val size = if (compact) Modifier.aspectRatio(BannerAspect) else Modifier.height(BannerHeight)
            TelvyImage(
                details.banners,
                contentDescription = null,
                modifier = Modifier.fillMaxWidth().then(size),
                shape = TelvyTheme.shapes.medium,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TelvyImage(
                details.channel.avatar,
                contentDescription = null,
                modifier = Modifier.size(AvatarSize),
                shape = CircleShape,
            )
            Spacer(Modifier.width(spacing.m))
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TelvyText(details.channel.name, style = typography.titleLarge, maxLines = 1)
                    if (details.isVerified) {
                        Spacer(Modifier.width(spacing.s))
                        TelvyText(
                            stringResource(Res.string.channel_verified),
                            style = typography.labelMedium,
                            color = TelvyTheme.colors.primary,
                        )
                    }
                }
                val subscribers = subscriberCountText(details.channel.subscriberCount)
                val meta = listOfNotNull(details.handle, subscribers.takeIf { it.isNotEmpty() })
                if (meta.isNotEmpty()) {
                    TelvyText(
                        if (meta.size == 2) stringResource(Res.string.format_separated, meta[0], meta[1]) else meta[0],
                        style = typography.labelMedium,
                        color = TelvyTheme.colors.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
        if (details.description.isNotBlank()) {
            TelvyText(
                details.description,
                style = typography.bodyMedium,
                color = TelvyTheme.colors.onSurfaceVariant,
                maxLines = DescriptionLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TabChips(
    tabs: List<ChannelTab>,
    selected: ChannelTab?,
    onSelect: (ChannelTab) -> Unit,
    focusOnStart: Boolean,
) {
    val requester = remember { FocusRequester() }
    Row(
        modifier = Modifier
            .testTag(ChannelTags.Tabs)
            .focusBleed(horizontal = true)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = FocusBleed)
            .dpadFocusGroup(),
        horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
    ) {
        tabs.forEach { tab ->
            val focus = if (focusOnStart && tab == selected) Modifier.initialFocus(requester) else Modifier
            TelvyChip(
                label = stringResource(tab.label),
                selected = tab == selected,
                onClick = { onSelect(tab) },
                modifier = focus.testTag(ChannelTags.tab(tab)),
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun TabGrid(
    tab: ChannelTab,
    paged: PagedList<ContentItem>,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onOpenVideo: (VideoId) -> Unit,
    onOpenPlaylist: (PlaylistId) -> Unit,
    modifier: Modifier,
    header: (@Composable () -> Unit)?,
) {
    // Channel items cannot be opened from a channel tab (no onOpenChannel), so they are not shown.
    val shown = remember(paged) { paged.copy(items = paged.items.filterNot { it is ContentItem.ChannelItem }) }
    if (shown.items.isEmpty() && paged.endReached && paged.error == null) {
        Column(modifier) {
            header?.invoke()
            TelvyMessage(stringResource(Res.string.channel_tab_empty))
        }
        return
    }
    ContentGrid(
        state = shown,
        key = ContentItem::key,
        onLoadMore = onLoadMore,
        onRetry = onRetry,
        modifier = modifier.testTag(ChannelTags.grid(tab)),
        header = header,
    ) { item ->
        when (item) {
            is ContentItem.VideoItem -> VideoCard(item.video, onClick = { onOpenVideo(item.video.id) })
            is ContentItem.PlaylistItem -> PlaylistCard(item.playlist, onClick = { onOpenPlaylist(item.playlist.id) })
            is ContentItem.ChannelItem -> Unit
        }
    }
}

private val ChannelTab.label: StringResource
    get() = when (this) {
        ChannelTab.Videos -> Res.string.channel_tab_videos
        ChannelTab.Shorts -> Res.string.channel_tab_shorts
        ChannelTab.Live -> Res.string.channel_tab_live
        ChannelTab.Playlists -> Res.string.channel_tab_playlists
    }
