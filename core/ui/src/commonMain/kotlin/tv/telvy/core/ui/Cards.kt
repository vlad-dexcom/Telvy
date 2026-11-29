package tv.telvy.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyCard
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.Channel
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.Video
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.channel_card_description
import tv.telvy.core.resources.format_separated
import tv.telvy.core.resources.library_watched_percent
import tv.telvy.core.resources.playlist_card_description
import tv.telvy.core.resources.video_card_description
import tv.telvy.core.resources.video_count
import tv.telvy.core.resources.video_live_badge
import kotlin.math.roundToInt
import kotlin.time.Clock

private const val ThumbnailAspect = 16f / 9f
private const val BadgeScrimAlpha = 0.75f
private val AvatarSize = 56.dp
private val ProgressHeight = 4.dp
private const val Percent = 100

/**
 * TelvyCard: 16:9 thumbnail with duration or LIVE badge, title (2 lines), channel name, "views · date" line.
 * [progress] (library §3.5) draws a watched-progress bar along the bottom of the thumbnail, clamped to 0..1; it is
 * not drawn when null or 0.
 */
@Composable
public fun VideoCard(video: Video, onClick: () -> Unit, modifier: Modifier = Modifier, progress: Float? = null) {
    val now = remember { Clock.System.now() }
    val watched = progress?.coerceIn(0f, 1f)?.takeIf { it > 0f }
    // third-party §3.6.3: the DeArrow title and thumbnail when they arrive, the YouTube ones until then.
    val branding by rememberVideoBranding(video.id)
    val title = branding?.title ?: video.title
    val brandedThumbnail = branding?.thumbnail
    val badge = if (video.isLive) stringResource(Res.string.video_live_badge) else TelvyFormat.duration(video.duration)
    val meta = separated(viewCountText(video.viewCount), relativeTimeText(video.publishedAt, now))
    val description = listOf(
        stringResource(Res.string.video_card_description, title, video.channel.name),
        badge,
        meta,
        watched?.let { stringResource(Res.string.library_watched_percent, (it * Percent).roundToInt().toString()) }
            .orEmpty(),
    ).filter { it.isNotEmpty() }.joinToString(", ")
    TelvyCard(onClick = onClick, modifier = modifier.semantics { contentDescription = description }) {
        Box(Modifier.fillMaxWidth().aspectRatio(ThumbnailAspect)) {
            TelvyImage(
                thumbnails = brandedThumbnail?.let(::listOf) ?: video.thumbnails,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                fallback = if (brandedThumbnail != null) video.thumbnails else emptyList(),
            )
            if (badge.isNotEmpty()) {
                val lift = if (watched != null) Modifier.padding(bottom = ProgressHeight) else Modifier
                Badge(badge, Modifier.align(Alignment.BottomEnd).then(lift))
            }
            if (watched != null) ProgressBar(watched, Modifier.align(Alignment.BottomStart))
        }
        CardText(title = title, lines = listOf(video.channel.name, meta))
    }
}

/** Round avatar, name, subscriber count (+ optional description/video count line). */
@Composable
public fun ChannelCard(
    channel: Channel,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
) {
    val subscribers = subscriberCountText(channel.subscriberCount)
    val description = listOf(
        stringResource(Res.string.channel_card_description, channel.name, subscribers).trimEnd(' ', ','),
        subtitle.orEmpty(),
    ).filter { it.isNotEmpty() }.joinToString(", ")
    TelvyCard(onClick = onClick, modifier = modifier.semantics { contentDescription = description }) {
        Row(Modifier.padding(TelvyTheme.spacing.s), verticalAlignment = Alignment.CenterVertically) {
            TelvyImage(
                channel.avatar,
                contentDescription = null,
                modifier = Modifier.size(AvatarSize),
                shape = CircleShape,
            )
            Spacer(Modifier.width(TelvyTheme.spacing.s))
            CardText(title = channel.name, lines = listOf(subscribers, subtitle.orEmpty()), padded = false)
        }
    }
}

/** Thumbnail with video-count badge, title, owner. */
@Composable
public fun PlaylistCard(playlist: Playlist, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val count = playlist.videoCount?.let { pluralStringResource(Res.plurals.video_count, it, it.toString()) }.orEmpty()
    val description = stringResource(Res.string.playlist_card_description, playlist.title, count).trimEnd(' ', ',')
    TelvyCard(onClick = onClick, modifier = modifier.semantics { contentDescription = description }) {
        Box(Modifier.fillMaxWidth().aspectRatio(ThumbnailAspect)) {
            TelvyImage(playlist.thumbnails, contentDescription = null, modifier = Modifier.fillMaxSize())
            if (count.isNotEmpty()) Badge(count, Modifier.align(Alignment.BottomEnd))
        }
        CardText(title = playlist.title, lines = listOf(playlist.owner?.name.orEmpty()))
    }
}

@Composable
private fun ProgressBar(fraction: Float, modifier: Modifier = Modifier) {
    val colors = TelvyTheme.colors
    Box(
        modifier
            .testTag(VideoCardTags.PROGRESS)
            .fillMaxWidth()
            .height(ProgressHeight)
            .background(colors.scrim.copy(alpha = BadgeScrimAlpha)),
    ) {
        Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(colors.primary))
    }
}

/** Test tags of [VideoCard] parts. */
internal object VideoCardTags {
    const val PROGRESS: String = "video_card_progress"
}

@Composable
private fun separated(first: String, second: String): String = when {
    first.isEmpty() -> second
    second.isEmpty() -> first
    else -> stringResource(Res.string.format_separated, first, second)
}

@Composable
private fun Badge(text: String, modifier: Modifier = Modifier) {
    val spacing = TelvyTheme.spacing
    TelvyText(
        text = text,
        style = TelvyTheme.typography.labelMedium,
        color = TelvyTheme.colors.onBackground,
        maxLines = 1,
        modifier = modifier
            .padding(spacing.xs)
            .background(TelvyTheme.colors.scrim.copy(alpha = BadgeScrimAlpha), TelvyTheme.shapes.small)
            .padding(horizontal = spacing.xs),
    )
}

@Composable
private fun CardText(title: String, lines: List<String>, padded: Boolean = true) {
    val typography = TelvyTheme.typography
    Column(if (padded) Modifier.padding(TelvyTheme.spacing.s) else Modifier) {
        TelvyText(title, style = typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        lines.filter { it.isNotEmpty() }.forEach { line ->
            TelvyText(
                line,
                style = typography.labelMedium,
                color = TelvyTheme.colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
