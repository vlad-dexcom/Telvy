package tv.telvy.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.tabularNumbers
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.video_live_badge
import kotlin.time.Duration

private val LiveDotSize = 6.dp
private val BadgeVerticalPadding = 2.dp
private val BadgeIconSize = 16.dp

/**
 * Pill on `colors.live` with a static 6dp `onLive` dot and the localized `video_live_badge` text in
 * `typography.labelSmall`, `onLive` (cards-and-rows-restyle §3.1). Standalone it exposes its text; inside a card it is
 * covered by the card's content description. Not focusable, never animates.
 */
@Composable
public fun LiveBadge(modifier: Modifier = Modifier) {
    val colors = TelvyTheme.colors
    BadgeRow(fill = colors.live, shape = TelvyTheme.shapes.pill, modifier = modifier) {
        Box(Modifier.size(LiveDotSize).background(colors.onLive, CircleShape))
        TelvyText(
            text = stringResource(Res.string.video_live_badge),
            style = TelvyTheme.typography.labelSmall,
            color = colors.onLive,
            maxLines = 1,
        )
    }
}

/**
 * `TelvyFormat.duration(duration)` in `typography.labelMedium.tabularNumbers()`, `onScrim` on `colors.scrim`,
 * `shapes.pill`. Draws nothing (zero size) when the formatted text is empty (null/negative duration).
 */
@Composable
public fun DurationBadge(duration: Duration?, modifier: Modifier = Modifier) {
    val text = TelvyFormat.duration(duration)
    if (text.isEmpty()) return
    ScrimBadge(text = text, modifier = modifier)
}

public enum class QualityBadgeStyle { Standard, Accessibility }

/**
 * Technical badge ("4K", "HDR", "CC"): `shapes.small`, `surfaceVariant` fill, `strokes.hairline` `outline` border,
 * `typography.labelSmall`; text `primary` for Standard, `onSurfaceVariant` for Accessibility. [text] is caller
 * supplied (technical tokens are not translated). Intended for non-image surfaces (player menus, details).
 */
@Composable
public fun QualityBadge(
    text: String,
    modifier: Modifier = Modifier,
    style: QualityBadgeStyle = QualityBadgeStyle.Standard,
) {
    val colors = TelvyTheme.colors
    val shape = TelvyTheme.shapes.small
    TelvyText(
        text = text,
        style = TelvyTheme.typography.labelSmall,
        color = if (style == QualityBadgeStyle.Standard) colors.primary else colors.onSurfaceVariant,
        maxLines = 1,
        modifier = modifier
            .clip(shape)
            .background(colors.surfaceVariant, shape)
            .border(TelvyTheme.strokes.hairline, colors.outline, shape)
            .padding(horizontal = TelvyTheme.spacing.xs, vertical = BadgeVerticalPadding),
    )
}

/** `DurationBadge` look for any text, with an optional leading icon (PlaylistCard's count badge). */
@Composable
internal fun ScrimBadge(text: String, modifier: Modifier = Modifier, icon: TelvyIcon? = null) {
    val colors = TelvyTheme.colors
    BadgeRow(fill = colors.scrim, shape = TelvyTheme.shapes.pill, modifier = modifier) {
        if (icon != null) TelvyIcon(icon, contentDescription = null, size = BadgeIconSize, tint = colors.onScrim)
        TelvyText(
            text = text,
            style = TelvyTheme.typography.labelMedium.tabularNumbers(),
            color = colors.onScrim,
            maxLines = 1,
        )
    }
}

@Composable
private fun BadgeRow(
    fill: Color,
    shape: Shape,
    modifier: Modifier,
    gap: Dp = TelvyTheme.spacing.xs,
    content: @Composable () -> Unit,
) {
    Row(
        modifier = modifier
            .clip(shape)
            .background(fill, shape)
            .padding(horizontal = TelvyTheme.spacing.s, vertical = BadgeVerticalPadding),
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}
