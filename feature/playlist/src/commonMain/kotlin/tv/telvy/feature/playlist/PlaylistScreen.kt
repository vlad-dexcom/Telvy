package tv.telvy.feature.playlist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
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
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.playlist_empty
import tv.telvy.core.resources.playlist_play_all
import tv.telvy.core.resources.video_count
import tv.telvy.core.ui.ContentGrid
import tv.telvy.core.ui.ErrorState
import tv.telvy.core.ui.LoadState
import tv.telvy.core.ui.PagedList
import tv.telvy.core.ui.TelvyImage
import tv.telvy.core.ui.VideoCard

private const val ThumbnailAspect = 16f / 9f
private const val DescriptionLines = 4
private val HeaderMaxWidth = 400.dp

/**
 * Playlist header (thumbnail, title, owner, count, description, **Play all**) and its paged items
 * (features-public §3.8, §3.9). Play all and an item both play in playlist context via [onPlay].
 */
@Composable
public fun PlaylistScreen(
    viewModel: PlaylistViewModel,
    onPlay: (VideoId, PlaylistId) -> Unit,
    onOpenChannel: (ChannelId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    when (val header = state.header) {
        LoadState.Loading -> TelvyLoading(modifier.testTag(PlaylistTags.Loading))
        is LoadState.Failed -> ErrorState(header.error, onRetry = viewModel::retry, modifier = modifier)
        is LoadState.Loaded -> PlaylistContent(
            header = header.value,
            items = state.items,
            onLoadMore = viewModel::loadMore,
            onRetry = viewModel::retry,
            onPlay = { video -> onPlay(video, header.value.playlist.id) },
            onOpenChannel = onOpenChannel,
            modifier = modifier,
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun PlaylistContent(
    header: PlaylistHeader,
    items: PagedList<Video>,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onPlay: (VideoId) -> Unit,
    onOpenChannel: (ChannelId) -> Unit,
    modifier: Modifier,
) {
    val info = LocalAdaptiveInfo.current
    val compact = info.deviceType == DeviceType.Phone && info.windowSizeClass.width == WindowWidthSizeClass.Compact
    val headerContent: @Composable () -> Unit = {
        Header(header, firstVideo = items.items.firstOrNull()?.id, onPlay, onOpenChannel)
    }
    Box(modifier.fillMaxSize().padding(info.contentPadding)) {
        if (compact) {
            // Phone compact: header, then items (the header scrolls with the list).
            Items(items, onLoadMore, onRetry, onPlay, Modifier.fillMaxSize(), headerContent)
        } else {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.l)) {
                Box(Modifier.widthIn(max = HeaderMaxWidth).fillMaxWidth(HeaderFraction).fillMaxHeight()) {
                    Box(
                        Modifier.focusBleed(vertical = true).verticalScroll(rememberScrollState())
                            .padding(vertical = FocusBleed),
                    ) { headerContent() }
                }
                Items(items, onLoadMore, onRetry, onPlay, Modifier.weight(1f).fillMaxHeight(), header = null)
            }
        }
    }
}

private const val HeaderFraction = 0.33f

@Composable
private fun Header(
    header: PlaylistHeader,
    firstVideo: VideoId?,
    onPlay: (VideoId) -> Unit,
    onOpenChannel: (ChannelId) -> Unit,
) {
    val spacing = TelvyTheme.spacing
    val typography = TelvyTheme.typography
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
        playlist.owner?.let { owner ->
            TelvyButton(
                onClick = { onOpenChannel(owner.id) },
                style = TelvyButtonStyle.Secondary,
                modifier = Modifier.testTag(PlaylistTags.Owner),
            ) {
                TelvyText(owner.name, style = typography.labelLarge, maxLines = 1)
            }
        }
        playlist.videoCount?.let { count ->
            TelvyText(
                pluralStringResource(Res.plurals.video_count, count, count.toString()),
                style = typography.labelMedium,
                color = TelvyTheme.colors.onSurfaceVariant,
            )
        }
        header.description?.takeIf { it.isNotBlank() }?.let { description ->
            TelvyText(
                description,
                style = typography.bodyMedium,
                color = TelvyTheme.colors.onSurfaceVariant,
                maxLines = DescriptionLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (firstVideo != null) {
            val focus = if (focusOnStart) Modifier.initialFocus(requester) else Modifier
            TelvyButton(onClick = { onPlay(firstVideo) }, modifier = focus.testTag(PlaylistTags.PlayAll)) {
                TelvyText(stringResource(Res.string.playlist_play_all), style = typography.labelLarge)
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun Items(
    items: PagedList<Video>,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onPlay: (VideoId) -> Unit,
    modifier: Modifier,
    header: (@Composable () -> Unit)?,
) {
    if (items.items.isEmpty() && items.endReached && items.error == null) {
        Column(modifier) {
            header?.invoke()
            TelvyMessage(stringResource(Res.string.playlist_empty))
        }
        return
    }
    ContentGrid(
        state = items,
        key = { it.id.value },
        onLoadMore = onLoadMore,
        onRetry = onRetry,
        modifier = modifier.testTag(PlaylistTags.Items),
        header = header,
    ) { video ->
        VideoCard(video, onClick = { onPlay(video.id) }, modifier = Modifier.testTag(PlaylistTags.item(video.id)))
    }
}
