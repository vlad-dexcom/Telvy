package tv.telvy.feature.video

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass
import tv.telvy.core.designsystem.adaptive.safeContentPadding
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyLoading
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.format_separated
import tv.telvy.core.resources.remote_sender_play_on_tv
import tv.telvy.core.resources.video_chapters
import tv.telvy.core.resources.video_dislikes
import tv.telvy.core.resources.video_dislikes_estimate
import tv.telvy.core.resources.video_likes
import tv.telvy.core.resources.video_play
import tv.telvy.core.resources.video_premieres_soon
import tv.telvy.core.resources.video_related
import tv.telvy.core.resources.video_show_less
import tv.telvy.core.resources.video_show_more
import tv.telvy.core.ui.ChannelCard
import tv.telvy.core.ui.ErrorState
import tv.telvy.core.ui.LocalVideoBranding
import tv.telvy.core.ui.PlaylistCard
import tv.telvy.core.ui.TelvyFormat
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.TelvyImage
import tv.telvy.core.ui.VideoBranding
import tv.telvy.core.ui.VideoCard
import tv.telvy.core.ui.relativeTimeText
import tv.telvy.core.ui.rememberCountFormatter
import tv.telvy.core.ui.viewCountText
import tv.telvy.data.youtube.api.Chapter
import tv.telvy.data.youtube.api.ContentItem
import kotlin.time.Clock
import kotlin.time.Duration

@Suppress("LongParameterList") // normative signature (features-public §3.6)
@Composable
public fun VideoScreen(
    viewModel: VideoViewModel,
    onPlay: (VideoId, startPosition: Duration) -> Unit,
    onOpenVideo: (VideoId) -> Unit,
    onOpenChannel: (ChannelId) -> Unit,
    onOpenPlaylist: (PlaylistId) -> Unit,
    modifier: Modifier = Modifier,
    /** remote-sender §3.8: "Play on TV" next to Play, Phone only; null (TV, Desktop) hides it. */
    onPlayOnTv: ((VideoId) -> Unit)? = null,
) {
    val state by viewModel.state.collectAsState()
    val phone = LocalAdaptiveInfo.current.deviceType == DeviceType.Phone
    val actions = VideoActions(
        onPlay = onPlay,
        onPlayOnTv = onPlayOnTv?.takeIf { phone },
        onOpenVideo = onOpenVideo,
        onOpenChannel = onOpenChannel,
        onOpenPlaylist = onOpenPlaylist,
        onToggleDescription = viewModel::toggleDescription,
        onRetryRelated = viewModel::retryRelated,
    )
    when (val s = state) {
        VideoUiState.Loading -> TelvyLoading(modifier)
        is VideoUiState.Error -> ErrorState(s.error, onRetry = viewModel::retry, modifier = modifier)
        is VideoUiState.Content -> VideoContent(s, actions, modifier)
    }
}

@Suppress("LongParameterList")
internal class VideoActions(
    val onPlay: (VideoId, Duration) -> Unit,
    val onPlayOnTv: ((VideoId) -> Unit)? = null,
    val onOpenVideo: (VideoId) -> Unit,
    val onOpenChannel: (ChannelId) -> Unit,
    val onOpenPlaylist: (PlaylistId) -> Unit,
    val onToggleDescription: () -> Unit,
    val onRetryRelated: () -> Unit,
)

/** §3.9: two columns (details | related) on TV, Desktop and wide phones; a single column on compact phones. */
@Composable
internal fun VideoContent(state: VideoUiState.Content, actions: VideoActions, modifier: Modifier = Modifier) {
    val adaptive = LocalAdaptiveInfo.current
    // third-party §3.6.3: the DeArrow title (and thumbnail) once it arrives, the YouTube ones until then.
    val video = state.details.video
    val brandingProvider = LocalVideoBranding.current
    val branding by produceState<VideoBranding?>(null, video.id, brandingProvider) {
        value = brandingProvider.branding(video.id)
    }
    val header = Header(
        title = branding?.title ?: video.title,
        dislikes = state.votes?.let { rememberCountFormatter().compact(it.dislikes) },
    )
    val padding = safeContentPadding
    val direction = LocalLayoutDirection.current
    val spacing = TelvyTheme.spacing
    if (adaptive.windowSizeClass.width == WindowWidthSizeClass.Compact) {
        LazyColumn(
            modifier = modifier.fillMaxSize().testTag(VideoTags.SINGLE_COLUMN),
            contentPadding = PaddingValues(spacing.m),
            verticalArrangement = Arrangement.spacedBy(spacing.m),
        ) {
            item {
                val branded = branding?.thumbnail
                TelvyImage(
                    thumbnails = branded?.let(::listOf) ?: video.thumbnails,
                    contentDescription = null,
                    modifier = Modifier.fillMaxWidth().aspectRatio(ThumbnailAspect),
                    fallback = if (branded != null) video.thumbnails else emptyList(),
                )
            }
            details(state, header, actions)
            related(state, actions)
        }
    } else {
        Row(
            // The columns scroll up to the top/bottom screen edges with the safe area as content padding (§3.5a).
            modifier = modifier.fillMaxSize()
                .padding(start = padding.calculateStartPadding(direction), end = padding.calculateEndPadding(direction))
                .testTag(VideoTags.TWO_COLUMNS),
            horizontalArrangement = Arrangement.spacedBy(spacing.l),
        ) {
            val columnPadding = PaddingValues(
                start = spacing.m,
                end = spacing.m,
                top = padding.calculateTopPadding() + spacing.m,
                bottom = padding.calculateBottomPadding() + spacing.m,
            )
            LazyColumn(
                modifier = Modifier.weight(DetailsWeight).fillMaxHeight().dpadFocusGroup(),
                contentPadding = columnPadding,
                verticalArrangement = Arrangement.spacedBy(spacing.m),
            ) { details(state, header, actions) }
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxHeight().dpadFocusGroup().testTag(VideoTags.RELATED),
                contentPadding = columnPadding,
                verticalArrangement = Arrangement.spacedBy(spacing.m),
            ) { related(state, actions) }
        }
    }
}

/** Header texts resolved in composition: the displayed (possibly DeArrow) title and the formatted dislikes. */
private class Header(val title: String, val dislikes: String?)

@Suppress("LongMethod") // The details column, item by item (§3.6).
private fun LazyListScope.details(state: VideoUiState.Content, header: Header, actions: VideoActions) {
    val details = state.details
    val video = details.video
    item(key = "title") {
        TelvyText(
            header.title,
            style = TelvyTheme.typography.headlineMedium,
            modifier = Modifier.testTag(VideoTags.TITLE),
        )
    }
    item(key = "play") {
        val playOnTv = actions.onPlayOnTv?.takeIf { !details.isUpcoming }
        if (playOnTv == null) {
            PlayOrPremiere(details.isUpcoming) { actions.onPlay(video.id, Duration.ZERO) }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s)) {
                PlayOrPremiere(details.isUpcoming) { actions.onPlay(video.id, Duration.ZERO) }
                TelvyButton(
                    onClick = { playOnTv(video.id) },
                    style = TelvyButtonStyle.Secondary,
                    modifier = Modifier.testTag(VideoTags.PLAY_ON_TV),
                ) {
                    TelvyIcon(TelvyIcon.Cast, contentDescription = null)
                    TelvyText(
                        stringResource(Res.string.remote_sender_play_on_tv),
                        style = TelvyTheme.typography.labelLarge
                    )
                }
            }
        }
    }
    val channelId = video.channel.id
    if (channelId != null) {
        item(key = "channel") {
            TelvyButton(
                onClick = { actions.onOpenChannel(channelId) },
                style = TelvyButtonStyle.Secondary,
                modifier = Modifier.testTag(VideoTags.CHANNEL),
            ) { TelvyText(video.channel.name, style = TelvyTheme.typography.labelLarge) }
        }
    }
    item(key = "meta") {
        val now = remember { Clock.System.now() }
        val views = viewCountText(video.viewCount)
        val date = relativeTimeText(video.publishedAt, now)
        val meta = if (views.isNotEmpty() && date.isNotEmpty()) {
            stringResource(Res.string.format_separated, views, date)
        } else {
            views + date
        }
        if (meta.isNotEmpty()) TelvyText(meta, style = TelvyTheme.typography.bodyMedium)
    }
    if (details.likeCount != null || header.dislikes != null) {
        item(key = "counts") { Counts(details.likeCount, header.dislikes) }
    }
    if (details.description.isNotBlank()) {
        item(key = "description") { Description(details.description, state.descriptionExpanded, actions) }
    }
    if (details.chapters.isNotEmpty()) {
        item(key = "chapters_title") {
            TelvyText(stringResource(Res.string.video_chapters), style = TelvyTheme.typography.titleMedium)
        }
        items(details.chapters, key = { "chapter_${it.start.inWholeMilliseconds}" }) { chapter ->
            ChapterRow(chapter) { actions.onPlay(video.id, chapter.start) }
        }
    }
}

/** YouTube like count and, when RYD answered, the estimated dislikes (third-party §3.6.2). */
@Composable
private fun Counts(likeCount: Long?, dislikes: String?) {
    val formatter = rememberCountFormatter()
    Row(horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m)) {
        likeCount?.let {
            TelvyText(
                stringResource(Res.string.video_likes, formatter.compact(it)),
                style = TelvyTheme.typography.bodyMedium,
                modifier = Modifier.testTag(VideoTags.LIKES),
            )
        }
        dislikes?.let {
            val estimate = stringResource(Res.string.video_dislikes_estimate, it)
            TelvyText(
                stringResource(Res.string.video_dislikes, it),
                style = TelvyTheme.typography.bodyMedium,
                modifier = Modifier.testTag(VideoTags.DISLIKES).semantics { contentDescription = estimate },
            )
        }
    }
}

@Composable
private fun PlayOrPremiere(isUpcoming: Boolean, onPlay: () -> Unit) {
    if (isUpcoming) {
        TelvyText(
            stringResource(Res.string.video_premieres_soon),
            style = TelvyTheme.typography.titleMedium,
            modifier = Modifier.testTag(VideoTags.PREMIERES),
        )
    } else {
        val requester = remember { FocusRequester() }
        val focusFirst = LocalAdaptiveInfo.current.deviceType != DeviceType.Phone
        TelvyButton(
            onClick = onPlay,
            modifier = Modifier.testTag(VideoTags.PLAY).let { if (focusFirst) it.initialFocus(requester) else it },
        ) { TelvyText(stringResource(Res.string.video_play), style = TelvyTheme.typography.labelLarge) }
    }
}

@Composable
private fun Description(text: String, expanded: Boolean, actions: VideoActions) {
    Column(verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s)) {
        // Plain text only (§3.6, §5 row 3.7): URLs are not linkified and nothing leaves the app.
        TelvyText(
            text,
            style = TelvyTheme.typography.bodyMedium,
            maxLines = if (expanded) Int.MAX_VALUE else CollapsedLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag(VideoTags.DESCRIPTION),
        )
        TelvyButton(
            onClick = actions.onToggleDescription,
            style = TelvyButtonStyle.Secondary,
            modifier = Modifier.testTag(VideoTags.TOGGLE_DESCRIPTION),
        ) {
            val label = if (expanded) Res.string.video_show_less else Res.string.video_show_more
            TelvyText(stringResource(label), style = TelvyTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun ChapterRow(chapter: Chapter, onClick: () -> Unit) {
    TelvyButton(
        onClick = onClick,
        style = TelvyButtonStyle.Secondary,
        modifier = Modifier.fillMaxWidth().testTag(VideoTags.chapter(chapter.start)),
    ) {
        TelvyText(TelvyFormat.duration(chapter.start), style = TelvyTheme.typography.labelLarge)
        TelvyText(chapter.title, style = TelvyTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

private fun LazyListScope.related(state: VideoUiState.Content, actions: VideoActions) {
    if (state.related.isEmpty() && state.relatedError == null) return
    item(key = "related_title") {
        TelvyText(stringResource(Res.string.video_related), style = TelvyTheme.typography.titleMedium)
    }
    items(state.related, key = { it.key() }) { item ->
        val cardModifier = Modifier.fillMaxWidth().testTag(VideoTags.related(item.key()))
        when (item) {
            is ContentItem.VideoItem -> VideoCard(item.video, { actions.onOpenVideo(item.video.id) }, cardModifier)
            is ContentItem.ChannelItem ->
                ChannelCard(item.channel, { actions.onOpenChannel(item.channel.id) }, cardModifier, item.description)
            is ContentItem.PlaylistItem ->
                PlaylistCard(item.playlist, { actions.onOpenPlaylist(item.playlist.id) }, cardModifier)
        }
    }
    state.relatedError?.let { error ->
        item(key = "related_error") {
            Box(Modifier.fillMaxWidth()) { ErrorState(error, onRetry = actions.onRetryRelated) }
        }
    }
}

private fun ContentItem.key(): String = when (this) {
    is ContentItem.VideoItem -> "v_${video.id.value}"
    is ContentItem.ChannelItem -> "c_${channel.id.value}"
    is ContentItem.PlaylistItem -> "p_${playlist.id.value}"
}

private const val CollapsedLines = 3
private const val ThumbnailAspect = 16f / 9f
private const val DetailsWeight = 1.4f

internal object VideoTags {
    const val PLAY = "video_play"
    const val PLAY_ON_TV = "video_play_on_tv"
    const val TITLE = "video_title"
    const val LIKES = "video_likes"
    const val DISLIKES = "video_dislikes"
    const val PREMIERES = "video_premieres"
    const val CHANNEL = "video_channel"
    const val DESCRIPTION = "video_description"
    const val TOGGLE_DESCRIPTION = "video_toggle_description"
    const val SINGLE_COLUMN = "video_single_column"
    const val TWO_COLUMNS = "video_two_columns"
    const val RELATED = "video_related"

    fun chapter(start: Duration): String = "video_chapter_${start.inWholeMilliseconds}"

    fun related(key: String): String = "video_related_$key"
}
