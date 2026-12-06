package tv.telvy.feature.channel

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass
import tv.telvy.core.designsystem.adaptive.horizontalOnly
import tv.telvy.core.designsystem.adaptive.safeContentPadding
import tv.telvy.core.designsystem.adaptive.withoutTop
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.scrollerChrome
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
import tv.telvy.core.ui.CardKind
import tv.telvy.core.ui.ContentGrid
import tv.telvy.core.ui.EmptyState
import tv.telvy.core.ui.ErrorState
import tv.telvy.core.ui.LoadState
import tv.telvy.core.ui.LocalRowProbe
import tv.telvy.core.ui.PagedList
import tv.telvy.core.ui.PlaylistCard
import tv.telvy.core.ui.TelvyImage
import tv.telvy.core.ui.VideoCard
import tv.telvy.core.ui.component.TelvyTabs
import tv.telvy.core.ui.subscriberCountText
import tv.telvy.data.youtube.api.ChannelDetails
import tv.telvy.data.youtube.api.ChannelTab
import tv.telvy.data.youtube.api.ContentItem

private const val BannerAspect = 6.2f
private val BannerHeight = 120.dp
private val AvatarSize = 72.dp
private val CompactAvatarSize = 40.dp
private const val DescriptionLines = 2
private const val PlaceholderNameWidth = 0.4f
private const val PlaceholderMetaWidth = 0.25f

/**
 * Channel header (avatar, banner, handle, subscribers, verified, description) and Videos/Shorts/Live/Playlists tab
 * chips, each tab a paged grid (features-public §3.8, §3.9). Shorts are ordinary videos ([onOpenVideo]). There is no
 * subscribe control (signed-out, §2). Restyle (screens-restyle §3.7): banner with one bottom gradient into the
 * background, outlined circular avatar, [TelvyTabs] that select on Enter/click, skeletons and a static header
 * placeholder while loading. The header collapses into a compact bar (small avatar + name) above or beside the pinned
 * tabs once the grid is scrolled or, on TV, focused ([CollapsingChrome]).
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
        LoadState.Loading -> ChannelLoading(modifier.testTag(ChannelTags.Loading))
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

@Suppress("LongParameterList", "LongMethod")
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
    LocalRowProbe.current?.let { probe ->
        SideEffect { probe.rows[ProbeContent] = (probe.rows[ProbeContent] ?: 0) + 1 }
    }
    val info = LocalAdaptiveInfo.current
    val tv = info.deviceType == DeviceType.Tv
    // Phone compact: the compact bar sits above the tabs; elsewhere it shares the tabs' line (§3.7).
    val compact = info.deviceType == DeviceType.Phone && info.windowSizeClass.width == WindowWidthSizeClass.Compact
    val collapse = rememberHeaderCollapse()
    val tabs: @Composable () -> Unit = {
        TelvyTabs(
            tabs = details.tabs,
            selected = state.selectedTab,
            onSelect = onSelectTab,
            label = { stringResource(it.label) },
            modifier = Modifier.testTag(ChannelTags.Tabs).onFocusChanged {
                if (it.hasFocus) collapse.focusInGrid = false
            },
            tabModifier = { Modifier.testTag(ChannelTags.tab(it)) },
            focusSelectedOnStart = info.deviceType != DeviceType.Phone,
        )
    }
    // One saveable scope per tab: switching tabs keeps each tab's scroll position (AC-44).
    val holder = rememberSaveableStateHolder()
    val selected = state.selectedTab
    // Safe area once (designsystem-v2 §3.5a): the grid scrolls up to the screen edges with it as contentPadding; the
    // chrome above it is padded.
    val safe = safeContentPadding
    val spacing = TelvyTheme.spacing
    Box(modifier.fillMaxSize()) {
        if (selected == null) {
            Column(Modifier.padding(safe), verticalArrangement = Arrangement.spacedBy(spacing.m)) {
                ChannelHeader(details, compact)
                tabs()
                EmptyState(stringResource(Res.string.channel_no_tabs))
            }
            return@Box
        }
        val paged = state.tabs[selected] ?: PagedList.initial()
        // Collapsing header (§3.7): TV by focus/scroll position (CollapseDriver), Phone/Desktop also by drags/wheel.
        val scroll = if (tv) Modifier else Modifier.nestedScroll(collapse.nestedScroll)
        val top = safe.calculateTopPadding()
        Column(Modifier.fillMaxSize().padding(top = top).then(collapse.pointerObserver).then(scroll)) {
            // Above the grid on an opaque backing: the grid scrolls under the header and tabs, never over them.
            CollapsingChrome(
                collapse = collapse,
                inline = !compact,
                header = { ChannelHeader(details, compact) },
                identity = { CompactIdentity(details) },
                tabs = tabs,
                modifier = Modifier.scrollerChrome().padding(safe.horizontalOnly()).testTag(ChannelTags.Chrome),
            )
            Box(Modifier.chromeGap(collapse, expanded = spacing.m, collapsed = spacing.s))
            val gridModifier = Modifier.fillMaxWidth().weight(1f).onFocusChanged {
                if (it.hasFocus) collapse.focusInGrid = true
            }
            holder.SaveableStateProvider(selected.name) {
                val gridState = rememberLazyGridState()
                CollapseDriver(collapse, gridState, tv)
                TabGrid(
                    selected, paged, onLoadMore, onRetry, onOpenVideo, onOpenPlaylist, gridModifier, gridState,
                    safe.withoutTop(),
                )
            }
        }
    }
}

/** The collapsed bar's identity (§3.7): a small outlined avatar and the name; the full header keeps the semantics. */
@Composable
private fun CompactIdentity(details: ChannelDetails) {
    Row(
        Modifier.testTag(ChannelTags.CompactBar).clearAndSetSemantics { },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TelvyImage(
            details.channel.avatar,
            contentDescription = null,
            modifier = Modifier
                .size(CompactAvatarSize)
                .border(TelvyTheme.strokes.hairline, TelvyTheme.colors.outline, CircleShape),
            shape = CircleShape,
        )
        Spacer(Modifier.width(TelvyTheme.spacing.s))
        TelvyText(
            details.channel.name,
            style = TelvyTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ChannelHeader(details: ChannelDetails, compact: Boolean) {
    val spacing = TelvyTheme.spacing
    val typography = TelvyTheme.typography
    val colors = TelvyTheme.colors
    Column(Modifier.fillMaxWidth().testTag(ChannelTags.Header), verticalArrangement = Arrangement.spacedBy(spacing.s)) {
        if (details.banners.isNotEmpty()) Banner(details, compact)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TelvyImage(
                details.channel.avatar,
                contentDescription = null,
                modifier = Modifier
                    .size(AvatarSize)
                    .border(TelvyTheme.strokes.hairline, colors.outline, CircleShape)
                    .testTag(ChannelTags.Avatar),
                shape = CircleShape,
            )
            Spacer(Modifier.width(spacing.m))
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TelvyText(
                        details.channel.name,
                        style = typography.headlineMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).testTag(ChannelTags.Name),
                    )
                    if (details.isVerified) {
                        Spacer(Modifier.width(spacing.s))
                        TelvyText(
                            stringResource(Res.string.channel_verified),
                            style = typography.labelMedium,
                            color = colors.primary,
                        )
                    }
                }
                val subscribers = subscriberCountText(details.channel.subscriberCount)
                val meta = listOfNotNull(details.handle, subscribers.takeIf { it.isNotEmpty() })
                if (meta.isNotEmpty()) {
                    TelvyText(
                        if (meta.size == 2) stringResource(Res.string.format_separated, meta[0], meta[1]) else meta[0],
                        style = typography.labelMedium,
                        color = colors.onSurfaceMuted,
                        maxLines = 1,
                        modifier = Modifier.testTag(ChannelTags.Meta),
                    )
                }
            }
        }
        if (details.description.isNotBlank()) {
            TelvyText(
                details.description,
                style = typography.bodyMedium,
                color = colors.onSurfaceVariant,
                maxLines = DescriptionLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Banner (aspect ratio unchanged) with one bottom gradient into `background`; no blur (§3.7, AC-33). */
@Composable
private fun Banner(details: ChannelDetails, compact: Boolean) {
    val size = if (compact) Modifier.aspectRatio(BannerAspect) else Modifier.height(BannerHeight)
    val shape = TelvyTheme.shapes.medium
    val background = TelvyTheme.colors.background
    Box(Modifier.fillMaxWidth().then(size).clip(shape).testTag(ChannelTags.Banner)) {
        TelvyImage(details.banners, contentDescription = null, modifier = Modifier.fillMaxSize(), shape = shape)
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(0f to Color.Transparent, 1f to background))
                .testTag(ChannelTags.BannerGradient),
        )
    }
}

/**
 * Loading (§3.7): a static `surfaceVariant` header placeholder with the header's structure (banner, avatar, name and
 * meta lines; no animation, no semantics) above the skeleton grid, whose first cell is the one progress node.
 */
@Composable
private fun ChannelLoading(modifier: Modifier) {
    val info = LocalAdaptiveInfo.current
    val compact = info.deviceType == DeviceType.Phone && info.windowSizeClass.width == WindowWidthSizeClass.Compact
    val safe = safeContentPadding
    Column(
        modifier.fillMaxSize().padding(top = safe.calculateTopPadding()),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
    ) {
        Box(Modifier.padding(safe.horizontalOnly())) { HeaderPlaceholder(compact) }
        ContentGrid(
            state = PagedList(items = emptyList<ContentItem>(), isLoading = true, error = null, endReached = false),
            key = ContentItem::key,
            onLoadMore = {},
            onRetry = {},
            modifier = Modifier.fillMaxWidth().weight(1f),
            skeleton = CardKind.Video,
            contentPadding = safe.withoutTop(),
        ) {}
    }
}

@Composable
private fun HeaderPlaceholder(compact: Boolean) {
    val spacing = TelvyTheme.spacing
    val block = TelvyTheme.colors.surfaceVariant
    val shape = TelvyTheme.shapes.medium
    val typography = TelvyTheme.typography
    val density = LocalDensity.current
    Column(
        Modifier.fillMaxWidth().testTag(ChannelTags.HeaderPlaceholder).clearAndSetSemantics { },
        verticalArrangement = Arrangement.spacedBy(spacing.s),
    ) {
        val size = if (compact) Modifier.aspectRatio(BannerAspect) else Modifier.height(BannerHeight)
        Box(Modifier.fillMaxWidth().then(size).background(block, shape))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(AvatarSize).background(block, CircleShape))
            Spacer(Modifier.width(spacing.m))
            Column(verticalArrangement = Arrangement.spacedBy(spacing.s)) {
                val name = with(density) { typography.headlineMedium.fontSize.toPx().toDp() }
                val meta = with(density) { typography.labelMedium.fontSize.toPx().toDp() }
                Box(Modifier.fillMaxWidth(PlaceholderNameWidth).height(name).background(block, shape))
                Box(Modifier.fillMaxWidth(PlaceholderMetaWidth).height(meta).background(block, shape))
            }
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
    gridState: LazyGridState,
    contentPadding: PaddingValues,
) {
    val probeKey = probeGrid(tab)
    LocalRowProbe.current?.let { probe -> SideEffect { probe.rows[probeKey] = (probe.rows[probeKey] ?: 0) + 1 } }
    // Channel items cannot be opened from a channel tab (no onOpenChannel), so they are not shown.
    val shown = remember(paged) { paged.copy(items = paged.items.filterNot { it is ContentItem.ChannelItem }) }
    if (shown.items.isEmpty() && paged.endReached && paged.error == null) {
        Column(modifier.padding(contentPadding)) {
            EmptyState(stringResource(Res.string.channel_tab_empty))
        }
        return
    }
    ContentGrid(
        state = shown,
        key = ContentItem::key,
        onLoadMore = onLoadMore,
        onRetry = onRetry,
        modifier = modifier.testTag(ChannelTags.grid(tab)),
        skeleton = if (tab == ChannelTab.Playlists) CardKind.Playlist else CardKind.Video,
        contentPadding = contentPadding,
        gridState = gridState,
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

/** [LocalRowProbe] keys (tests only): compositions of [ChannelContent] and of each tab's [TabGrid]. */
internal const val ProbeContent = "channel:content"

internal fun probeGrid(tab: ChannelTab): String = "channel:grid:${tab.name}"
