package tv.telvy.feature.playlist

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass
import tv.telvy.core.designsystem.adaptive.safeContentPadding
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.focusBleed
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.focus.withFocusBleed
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.tabularNumbers
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.playlist_empty
import tv.telvy.core.resources.playlist_play_all
import tv.telvy.core.resources.video_count
import tv.telvy.core.ui.CardKind
import tv.telvy.core.ui.ContentGrid
import tv.telvy.core.ui.EmptyState
import tv.telvy.core.ui.ErrorState
import tv.telvy.core.ui.LoadState
import tv.telvy.core.ui.PagedList
import tv.telvy.core.ui.SkeletonCard
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.TelvyImage
import tv.telvy.core.ui.VideoCard
import tv.telvy.core.ui.component.CardMenu
import tv.telvy.core.ui.component.ChannelMenuHost
import tv.telvy.core.ui.component.ItemMenuAction
import tv.telvy.core.ui.component.LocalVideoMenuActions
import tv.telvy.core.ui.component.NoVideoMenuActions
import tv.telvy.core.ui.component.VideoCardMenuOverlay
import tv.telvy.core.ui.component.videoCardMenu
import tv.telvy.core.ui.paneGap

private const val ThumbnailAspect = 16f / 9f
private const val DescriptionLines = 4
private val HeaderMaxWidth = 400.dp

/**
 * Playlist header (thumbnail, title, owner, count, description, **Play all**) and its paged items
 * (features-public §3.8, §3.9). Play all and an item both play in playlist context via [onPlay]. Restyle
 * (screens-restyle §3.7): Play all is the Primary pill with a Play icon, the owner is a row, each item is a P1
 * [VideoCard] after its 1-based position; while loading, a static header placeholder and [SkeletonCard]s fill the
 * same slots that the content replaces.
 */
@Composable
public fun PlaylistScreen(
    viewModel: PlaylistViewModel,
    onPlay: (VideoId, PlaylistId) -> Unit,
    onOpenChannel: (ChannelId) -> Unit,
    modifier: Modifier = Modifier,
    /** remote-sender §3.8: extra video card menu entries (Play on TV, Add to TV queue); phones only. */
    videoMenuActions: (Video) -> List<ItemMenuAction> = NoVideoMenuActions,
): Unit = CompositionLocalProvider(LocalVideoMenuActions provides videoMenuActions) {
    val state by viewModel.state.collectAsState()
    val menu = rememberSaveable(saver = CardMenu.Saver) { CardMenu() }
    Box(modifier.fillMaxSize()) {
        PlaylistContent(state, viewModel, menu, onPlay, onOpenChannel, Modifier)
        val open = menu.open
        val container = viewModel.playlistId.value
        VideoCardMenuOverlay(
            menu = menu,
            video = open?.takeIf { it.container == container }
                ?.let { card -> state.items.items.firstOrNull { it.id.value == card.video } },
            target = state.channelTarget,
            toOpen = state.channelToOpen,
            host = viewModel,
            // The video's channel, which may differ from the playlist owner (video-card-menu §3.3).
            onOpenChannel = onOpenChannel,
        )
    }
}

@Suppress("LongParameterList") // Private: the screen's state and callbacks.
@Composable
private fun PlaylistContent(
    state: PlaylistUiState,
    viewModel: PlaylistViewModel,
    menu: CardMenu,
    onPlay: (VideoId, PlaylistId) -> Unit,
    onOpenChannel: (ChannelId) -> Unit,
    modifier: Modifier,
) {
    when (val header = state.header) {
        LoadState.Loading -> PlaylistLayout(
            header = { HeaderPlaceholder() },
            slots = placeholderSlots(),
            onLoadMore = {},
            onRetry = {},
            modifier = modifier.testTag(PlaylistTags.Loading),
        )
        is LoadState.Failed -> ErrorState(header.error, onRetry = viewModel::retry, modifier = modifier)
        is LoadState.Loaded -> {
            val items = state.items
            val onPlayItem: (VideoId) -> Unit = { video -> onPlay(video, header.value.playlist.id) }
            PlaylistLayout(
                header = {
                    Header(header.value, firstVideo = items.items.firstOrNull()?.id, onPlayItem, onOpenChannel)
                },
                slots = items.toSlots(onPlayItem, SlotMenu(menu, viewModel, viewModel.playlistId.value)),
                onLoadMore = viewModel::loadMore,
                onRetry = viewModel::retry,
                modifier = modifier,
            )
        }
    }
}

/** One cell of the items grid: an item with its 1-based position, or a loading placeholder in an item's slot. */
private sealed interface Slot {
    val key: String

    class Item(val video: Video, val position: Int, val onPlay: (VideoId) -> Unit, val menu: SlotMenu) : Slot {
        override val key: String get() = video.id.value
    }

    class Placeholder(val index: Int) : Slot {
        override val key: String get() = "placeholder:$index"
    }
}

/** The item menu of the playlist's entries (video-card-menu §3.3); the container is the playlist ID. */
private class SlotMenu(val menu: CardMenu, val host: ChannelMenuHost, val container: String)

private fun placeholderSlots(): PagedList<Slot> =
    PagedList(List(PlaceholderCount) { Slot.Placeholder(it) }, isLoading = false, error = null, endReached = true)

/** Items as slots; an initial load without items shows placeholders in the item slots. */
private fun PagedList<Video>.toSlots(onPlay: (VideoId) -> Unit, menu: SlotMenu): PagedList<Slot> =
    if (items.isEmpty() && isLoading && error == null) {
        placeholderSlots()
    } else {
        PagedList(items.mapIndexed { i, v -> Slot.Item(v, i + 1, onPlay, menu) }, isLoading, error, endReached)
    }

@Composable
private fun PlaylistLayout(
    header: @Composable () -> Unit,
    slots: PagedList<Slot>,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier,
) {
    val info = LocalAdaptiveInfo.current
    val compact = info.deviceType == DeviceType.Phone && info.windowSizeClass.width == WindowWidthSizeClass.Compact
    // Safe area once (designsystem-v2 §3.5a): both panes scroll up to the top/bottom (and the items to the end) screen
    // edges with the safe area as their content padding.
    val safe = safeContentPadding
    val direction = LocalLayoutDirection.current
    Box(modifier.fillMaxSize()) {
        if (compact) {
            // Phone compact: header, then items (the header scrolls with the list).
            Items(slots, onLoadMore, onRetry, Modifier.fillMaxSize(), header, safe)
        } else {
            val vertical = PaddingValues(top = safe.calculateTopPadding(), bottom = safe.calculateBottomPadding())
            Row(
                Modifier.fillMaxSize().padding(start = safe.calculateStartPadding(direction)),
                horizontalArrangement = Arrangement.spacedBy(paneGap()),
            ) {
                Box(Modifier.widthIn(max = HeaderMaxWidth).fillMaxWidth(HeaderFraction).fillMaxHeight()) {
                    Box(
                        Modifier.focusBleed(vertical, FocusBleed).verticalScroll(rememberScrollState())
                            .padding(vertical.withFocusBleed(FocusBleed)),
                    ) { header() }
                }
                Items(
                    slots,
                    onLoadMore,
                    onRetry,
                    Modifier.weight(1f).fillMaxHeight(),
                    header = null,
                    contentPadding = PaddingValues(
                        top = safe.calculateTopPadding(),
                        end = safe.calculateEndPadding(direction),
                        bottom = safe.calculateBottomPadding(),
                    ),
                )
            }
        }
    }
}

private const val HeaderFraction = 0.33f
private const val PlaceholderCount = 6
private const val PlaceholderTitleWidth = 0.8f
private const val PlaceholderLineWidth = 0.5f

@Composable
private fun Header(
    header: PlaylistHeader,
    firstVideo: VideoId?,
    onPlay: (VideoId) -> Unit,
    onOpenChannel: (ChannelId) -> Unit,
) {
    val spacing = TelvyTheme.spacing
    val typography = TelvyTheme.typography
    val colors = TelvyTheme.colors
    val playlist = header.playlist
    val requester = remember { FocusRequester() }
    val focusOnStart = LocalAdaptiveInfo.current.deviceType != DeviceType.Phone
    Column(
        Modifier.fillMaxWidth().testTag(PlaylistTags.Header).dpadFocusGroup(),
        verticalArrangement = Arrangement.spacedBy(spacing.s),
    ) {
        TelvyImage(
            playlist.thumbnails,
            contentDescription = null,
            modifier = Modifier.fillMaxWidth().aspectRatio(ThumbnailAspect),
            shape = TelvyTheme.shapes.medium,
        )
        TelvyText(playlist.title, style = typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        playlist.owner?.let { owner -> owner.id?.let { id -> owner to id } }?.let { (owner, id) ->
            TelvyButton(
                onClick = { onOpenChannel(id) },
                style = TelvyButtonStyle.Secondary,
                modifier = Modifier.testTag(PlaylistTags.Owner),
            ) {
                TelvyText(owner.name, style = typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        playlist.videoCount?.let { count ->
            TelvyText(
                pluralStringResource(Res.plurals.video_count, count, count.toString()),
                style = typography.labelMedium,
                color = colors.onSurfaceMuted,
            )
        }
        header.description?.takeIf { it.isNotBlank() }?.let { description ->
            TelvyText(
                description,
                style = typography.bodyMedium,
                color = colors.onSurfaceVariant,
                maxLines = DescriptionLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (firstVideo != null) {
            val focus = if (focusOnStart) Modifier.initialFocus(requester) else Modifier
            TelvyButton(onClick = { onPlay(firstVideo) }, modifier = focus.testTag(PlaylistTags.PlayAll)) {
                TelvyIcon(
                    TelvyIcon.Play,
                    contentDescription = null,
                    tint = colors.onPrimary,
                    modifier = Modifier.testTag(PlaylistTags.PlayAllIcon),
                )
                TelvyText(stringResource(Res.string.playlist_play_all), style = typography.labelLarge)
            }
        }
    }
}

/** Static `surfaceVariant` blocks in the header's place while loading (no animation, no semantics; §3.7). */
@Composable
private fun HeaderPlaceholder() {
    val block = TelvyTheme.colors.surfaceVariant
    val shape = TelvyTheme.shapes.medium
    val typography = TelvyTheme.typography
    val density = LocalDensity.current
    Column(
        Modifier.fillMaxWidth().testTag(PlaylistTags.HeaderPlaceholder).clearAndSetSemantics { },
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(ThumbnailAspect).background(block, shape))
        val title = with(density) { typography.titleLarge.fontSize.toPx().toDp() }
        val line = with(density) { typography.labelMedium.fontSize.toPx().toDp() }
        Box(Modifier.fillMaxWidth(PlaceholderTitleWidth).height(title).background(block, shape))
        Box(Modifier.fillMaxWidth(PlaceholderLineWidth).height(line).background(block, shape))
    }
}

@Suppress("LongParameterList") // Private: paging callbacks, modifier, optional header and the safe area.
@Composable
private fun Items(
    slots: PagedList<Slot>,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier,
    header: (@Composable () -> Unit)?,
    contentPadding: PaddingValues,
) {
    if (slots.items.isEmpty() && slots.endReached && slots.error == null) {
        Column(modifier.padding(contentPadding)) {
            header?.invoke()
            EmptyState(stringResource(Res.string.playlist_empty))
        }
        return
    }
    val numberWidth = positionWidth()
    ContentGrid(
        state = slots,
        key = Slot::key,
        onLoadMore = onLoadMore,
        onRetry = onRetry,
        modifier = modifier.testTag(PlaylistTags.Items),
        header = header,
        skeleton = CardKind.Video,
        contentPadding = contentPadding,
    ) { slot ->
        Row(horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s)) {
            Position(slot, numberWidth)
            Box(Modifier.weight(1f)) {
                when (slot) {
                    is Slot.Item -> VideoCard(
                        slot.video,
                        onClick = { slot.onPlay(slot.video.id) },
                        modifier = Modifier.testTag(PlaylistTags.item(slot.video.id)).videoCardMenu(
                            slot.menu.menu,
                            slot.menu.host,
                            slot.menu.container,
                            slot.video,
                            slot.position - 1,
                        ),
                    )
                    // One progress node for all placeholders (the first); the others are semantics-free.
                    is Slot.Placeholder -> SkeletonCard(
                        CardKind.Video,
                        Modifier.testTag(PlaylistTags.placeholder(slot.index))
                            .then(if (slot.index == 0) Modifier else Modifier.clearAndSetSemantics { }),
                    )
                }
            }
        }
    }
}

/** The 1-based position in `onSurfaceMuted`, `labelLarge.tabularNumbers()`; empty for a placeholder. */
@Composable
private fun Position(slot: Slot, width: Dp) {
    val text = (slot as? Slot.Item)?.position?.toString().orEmpty()
    TelvyText(
        text,
        style = TelvyTheme.typography.labelLarge.tabularNumbers().copy(textAlign = TextAlign.End),
        color = TelvyTheme.colors.onSurfaceMuted,
        maxLines = 1,
        modifier = Modifier
            .widthIn(min = width)
            .then(if (slot is Slot.Item) Modifier.testTag(PlaylistTags.position(slot.video.id)) else Modifier),
    )
}

/** Width of four tabular digits, so positions up to 9999 keep every card the same width (and height). */
@Composable
private fun positionWidth(): Dp {
    val measurer = rememberTextMeasurer()
    val style = TelvyTheme.typography.labelLarge.tabularNumbers()
    val density = LocalDensity.current
    return remember(style, density) {
        with(density) { measurer.measure(PositionSample, style).size.width.toDp() }
    }
}

private const val PositionSample = "0000"
