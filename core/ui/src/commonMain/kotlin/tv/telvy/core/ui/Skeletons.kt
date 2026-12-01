package tv.telvy.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.unit.Dp
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.theme.ElevationLevel
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.telvyElevation
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.state_loading
import kotlin.math.floor

private const val HeaderTitleWidth = 0.3f

/**
 * Static placeholder with exactly the bounds a [kind] card has at the same width (cards-and-rows-restyle §3.4 S1):
 * `TelvyCard`-shaped `surface` box with `surfaceVariant` blocks for media, title lines and metadata lines, laid out
 * by the same reserved-line text blocks as the cards. Not focusable, never animates (S2). Exposes
 * `progressBarRangeInfo = Indeterminate` and the localized `state_loading` content description.
 */
// Signature fixed by the spec (§3.4): kind first, so `SkeletonCard(CardKind.Channel)` reads like the cards.
@Suppress("ModifierParameter")
@Composable
public fun SkeletonCard(kind: CardKind = CardKind.Video, modifier: Modifier = Modifier) {
    SkeletonCard(kind, modifier, progressNode = true)
}

/** [progressNode] = false clears the semantics (all but one skeleton of a row/grid, S3/S4). */
@Composable
internal fun SkeletonCard(kind: CardKind, modifier: Modifier, progressNode: Boolean) {
    val loading = stringResource(Res.string.state_loading)
    val shape = TelvyTheme.shapes.medium
    val semantics = if (progressNode) {
        Modifier.clearAndSetSemantics {
            progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
            contentDescription = loading
        }
    } else {
        Modifier.clearAndSetSemantics { }
    }
    Column(modifier.then(semantics).clip(shape).telvyElevation(ElevationLevel.Level1, shape)) {
        SkeletonCardContent(kind)
    }
}

/** The inside of a [kind] card with placeholders; also sizes slots that must match a card (R2 tile, S5 error). */
@Composable
internal fun SkeletonCardContent(kind: CardKind) {
    val block = TelvyTheme.colors.surfaceVariant
    when (kind) {
        CardKind.Video, CardKind.Playlist -> {
            Box(Modifier.fillMaxWidth().aspectRatio(ThumbnailAspect).background(block))
            MediaCardText(title = null, line1 = null, line2 = null, hasLine2 = kind == CardKind.Video)
        }
        CardKind.Channel -> ChannelCardBody(name = null, subscribers = null, subtitle = null) {
            Box(Modifier.size(AvatarSize).clip(CircleShape).background(block))
        }
    }
}

/**
 * A header placeholder ([SectionHeader] height) and a non-scrollable row of [SkeletonCard]s of `minCardWidth` spaced
 * by `gutter`, filling the available width (the last one may be cut). One indeterminate progress node for the whole
 * row; the child cards' semantics are cleared.
 */
// Signature fixed by the spec (§3.4), as SkeletonCard.
@Suppress("ModifierParameter")
@Composable
public fun SkeletonRow(kind: CardKind = CardKind.Video, modifier: Modifier = Modifier) {
    val loading = stringResource(Res.string.state_loading)
    val info = LocalAdaptiveInfo.current
    Column(
        modifier.clearAndSetSemantics {
            progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
            contentDescription = loading
        },
    ) {
        Box(Modifier.fillMaxWidth().height(sectionHeaderHeight()), contentAlignment = Alignment.CenterStart) {
            Box(
                Modifier.fillMaxWidth(HeaderTitleWidth)
                    .height(with(LocalDensity.current) { TelvyTheme.typography.titleLarge.fontSize.toPx().toDp() })
                    .clip(TelvyTheme.shapes.small)
                    .background(TelvyTheme.colors.surfaceVariant),
            )
        }
        Spacer(Modifier.height(sectionHeaderGlowGap()))
        BoxWithConstraints(Modifier.fillMaxWidth().clipToBounds()) {
            val count = skeletonCount(maxWidth, info.minCardWidth, info.gutter)
            Row(
                Modifier.wrapContentWidth(Alignment.Start, unbounded = true),
                horizontalArrangement = Arrangement.spacedBy(info.gutter),
            ) {
                repeat(count) { SkeletonCard(kind, Modifier.width(info.minCardWidth), progressNode = false) }
            }
        }
    }
}

/** Whole [cardWidth] + [gutter] slots that fit in [width], plus one (cut at the edge): fills the width (S3). */
internal fun skeletonCount(width: Dp, cardWidth: Dp, gutter: Dp): Int =
    if (width == Dp.Infinity) 1 else floor((width + gutter) / (cardWidth + gutter)).toInt() + 1
