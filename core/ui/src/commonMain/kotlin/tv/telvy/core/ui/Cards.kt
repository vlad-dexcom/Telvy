package tv.telvy.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyCard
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
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.time.Clock

internal const val ThumbnailAspect = 16f / 9f
internal val AvatarSize = 56.dp
private val ProgressHeight = 3.dp
private const val Percent = 100
private const val ReservedLine = " "
private const val TitleLines = 2
private const val PlaceholderWidth = 0.9f
private const val PlaceholderLastLineWidth = 0.6f
private const val PlaceholderInset = 0.2f

/** The three card layouts; used to pick a matching skeleton (cards-and-rows-restyle §3.2). */
public enum class CardKind { Video, Playlist, Channel }

/**
 * TelvyCard (cards-and-rows-restyle §3.2): 16:9 thumbnail with a [LiveBadge] or [DurationBadge] at the bottom end, a
 * title that always reserves 2 lines, the channel name (`onSurfaceVariant`) and the "views · date" line
 * (`onSurfaceMuted`), so the card height depends only on its width and the device typography.
 * [progress] (library §3.5) draws a 3dp `primary` watched-progress bar over an `outlineStrong` track along the bottom
 * of the thumbnail, clamped to 0..1; it is not drawn when null or 0, and lifts the badge when drawn.
 */
@Composable
public fun VideoCard(video: Video, onClick: () -> Unit, modifier: Modifier = Modifier, progress: Float? = null) {
    LocalRowProbe.current?.let { probe ->
        SideEffect { probe.cards[video.id.value] = (probe.cards[video.id.value] ?: 0) + 1 }
    }
    val now = remember { Clock.System.now() }
    val watched = progress?.coerceIn(0f, 1f)?.takeIf { it > 0f }
    // third-party §3.6.3: the DeArrow title and thumbnail when they arrive, the YouTube ones until then.
    val branding by rememberVideoBranding(video.id)
    val title = branding?.title ?: video.title
    val brandedThumbnail = branding?.thumbnail
    val badge = if (video.isLive) stringResource(Res.string.video_live_badge) else TelvyFormat.duration(video.duration)
    val meta = if (video.metadata.isNotEmpty()) {
        video.metadata.reduce { line, part -> separated(line, part) }
    } else {
        separated(viewCountText(video.viewCount), relativeTimeText(video.publishedAt, now))
    }
    // Only the templates are resolved in composition; the description is built when semantics are read (AC-30).
    val byTemplate = stringResource(Res.string.video_card_description)
    val watchedTemplate = stringResource(Res.string.library_watched_percent)
    val channelName = video.channel.name
    TelvyCard(
        onClick = onClick,
        modifier = modifier.semantics {
            contentDescription = describe(
                byTemplate.withArgs(title, channelName),
                badge,
                meta,
                watched?.let { watchedTemplate.withArgs((it * Percent).roundToInt().toString()) }.orEmpty(),
            )
        },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(ThumbnailAspect)) {
            TelvyImage(
                thumbnails = brandedThumbnail?.let(::listOf) ?: video.thumbnails,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                fallback = if (brandedThumbnail != null) video.thumbnails else emptyList(),
            )
            val inset = TelvyTheme.spacing.xs
            val lift = if (watched != null) ProgressHeight else 0.dp
            val badgeModifier = Modifier.align(Alignment.BottomEnd).padding(end = inset, bottom = inset + lift)
            if (video.isLive) LiveBadge(badgeModifier) else DurationBadge(video.duration, badgeModifier)
            if (watched != null) ProgressBar(watched, Modifier.align(Alignment.BottomStart))
        }
        MediaCardText(title = title, line1 = video.channel.name, line2 = meta)
    }
}

/**
 * Round 56dp avatar and, in a fixed 3-line column, the name (`titleMedium`, 1 line), the subscriber count and the
 * optional [subtitle] (`onSurfaceMuted`, each 1 reserved line). Fills the width it is given.
 */
@Composable
public fun ChannelCard(
    channel: Channel,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
) {
    val subscribers = subscriberCountText(channel.subscriberCount)
    val template = stringResource(Res.string.channel_card_description)
    TelvyCard(
        onClick = onClick,
        modifier = modifier.semantics {
            contentDescription =
                describe(template.withArgs(channel.name, subscribers).trimEnd(' ', ','), subtitle.orEmpty())
        },
    ) {
        ChannelCardBody(name = channel.name, subscribers = subscribers, subtitle = subtitle.orEmpty()) {
            TelvyImage(
                channel.avatar,
                contentDescription = null,
                modifier = Modifier.size(AvatarSize),
                shape = CircleShape,
            )
        }
    }
}

/** Thumbnail with a scrim video-count badge (PlaylistPlay icon), a title reserving 2 lines and the owner line. */
@Composable
public fun PlaylistCard(playlist: Playlist, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val count = playlist.videoCount?.let { pluralStringResource(Res.plurals.video_count, it, it.toString()) }.orEmpty()
    val template = stringResource(Res.string.playlist_card_description)
    TelvyCard(
        onClick = onClick,
        modifier = modifier.semantics {
            contentDescription = template.withArgs(playlist.title, count).trimEnd(' ', ',')
        },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(ThumbnailAspect)) {
            TelvyImage(playlist.thumbnails, contentDescription = null, modifier = Modifier.fillMaxSize())
            if (count.isNotEmpty()) {
                ScrimBadge(
                    text = count,
                    icon = TelvyIcon.PlaylistPlay,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(TelvyTheme.spacing.xs),
                )
            }
        }
        MediaCardText(title = playlist.title, line1 = playlist.owner?.name.orEmpty())
    }
}

/**
 * Text block of video and playlist cards: title (max 2 lines), [line1] in `onSurfaceVariant` and, for videos,
 * [line2] in `onSurfaceMuted`; every line is reserved even when empty. A 1-line title keeps the block's 2-line height,
 * but the lines follow it directly and the unused title line is left at the bottom (cards-and-rows-restyle §3.2).
 * `null` texts draw skeleton blocks (a skeleton title takes its 2 lines).
 */
@Composable
internal fun MediaCardText(title: String?, line1: String?, line2: String? = null, hasLine2: Boolean = line2 != null) {
    val typography = TelvyTheme.typography
    val colors = TelvyTheme.colors
    // Bottom of the title's first line when it has only one (else -1), written by its text layout, which runs inside
    // this layout's measure (no extra frame).
    val singleLineBottom = remember { FloatArray(1) }
    Layout(
        content = {
            CardLine(
                title,
                typography.titleMedium,
                colors.onSurface,
                lines = TitleLines,
                onTextLayout = { singleLineBottom[0] = if (it.lineCount == 1) it.getLineBottom(0) else -1f },
            )
            CardLine(line1, typography.labelMedium, colors.onSurfaceVariant)
            if (hasLine2) CardLine(line2, typography.labelMedium, colors.onSurfaceMuted)
        },
        modifier = Modifier.fillMaxWidth().padding(TelvyTheme.spacing.s),
    ) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minHeight = 0)) }
        val titleBlock = placeables.first()
        val bottom = singleLineBottom[0]
        // The reserved 2-line title height is kept (equal card heights, §3.4 S1); only the lines move up.
        val linesTop = if (title != null && bottom >= 0f) ceil(bottom).toInt() else titleBlock.height
        val height = titleBlock.height + placeables.drop(1).sumOf { it.height }
        layout(constraints.maxWidth, height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
            titleBlock.placeRelative(0, 0)
            var y = linesTop
            placeables.drop(1).forEach {
                it.placeRelative(0, y)
                y += it.height
            }
        }
    }
}

/** Channel card row: [avatar], `spacing.s` gap, name / subscribers / subtitle (1 reserved line each). */
@Composable
internal fun ChannelCardBody(name: String?, subscribers: String?, subtitle: String?, avatar: @Composable () -> Unit) {
    val typography = TelvyTheme.typography
    val colors = TelvyTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(TelvyTheme.spacing.s),
        horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        avatar()
        Column(Modifier.weight(1f)) {
            CardLine(name, typography.titleMedium, colors.onSurface)
            CardLine(subscribers, typography.labelMedium, colors.onSurfaceMuted)
            CardLine(subtitle, typography.labelMedium, colors.onSurfaceMuted)
        }
    }
}

/**
 * One card text with `minLines = maxLines = lines`, so its height never depends on the text. An empty text keeps
 * its lines but adds no semantics; a `null` text is a skeleton placeholder (`surfaceVariant` blocks).
 */
@Composable
private fun CardLine(
    text: String?,
    style: TextStyle,
    color: Color,
    lines: Int = 1,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
) {
    val reserved = text.isNullOrEmpty()
    val block = TelvyTheme.colors.surfaceVariant
    BasicText(
        text = if (reserved) ReservedLine else text.orEmpty(),
        style = style.copy(color = color),
        overflow = TextOverflow.Ellipsis,
        maxLines = lines,
        minLines = lines,
        onTextLayout = onTextLayout,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (reserved) Modifier.clearAndSetSemantics { } else Modifier)
            .then(if (text == null) Modifier.drawBehind { placeholderBlocks(lines, block) } else Modifier),
    )
}

private fun DrawScope.placeholderBlocks(lines: Int, color: Color) {
    val line = size.height / lines
    val radius = CornerRadius(line * PlaceholderInset)
    repeat(lines) { i ->
        val fraction = if (lines > 1 && i == lines - 1) PlaceholderLastLineWidth else PlaceholderWidth
        drawRoundRect(
            color = color,
            topLeft = Offset(0f, i * line + line * PlaceholderInset),
            size = Size(size.width * fraction, line * (1 - 2 * PlaceholderInset)),
            cornerRadius = radius,
        )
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
            .background(colors.outlineStrong),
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
