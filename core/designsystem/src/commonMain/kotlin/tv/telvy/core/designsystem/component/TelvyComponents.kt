package tv.telvy.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.focus.focusHighlight
import tv.telvy.core.designsystem.theme.ElevationLevel
import tv.telvy.core.designsystem.theme.LocalContentColor
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.telvyElevation
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_retry
import tv.telvy.core.resources.error_generic
import tv.telvy.core.resources.state_loading

@Composable
public fun TelvySurface(
    modifier: Modifier = Modifier,
    color: Color = TelvyTheme.colors.surface,
    contentColor: Color = TelvyTheme.colors.onSurface,
    shape: Shape = RectangleShape,
    content: @Composable () -> Unit,
) {
    Box(modifier.clip(shape).background(color, shape), propagateMinConstraints = true) {
        CompositionLocalProvider(LocalContentColor provides contentColor, content = content)
    }
}

/** [Color.Unspecified] resolves to the style's color, then to the content color of the nearest surface. */
@Suppress("LongParameterList") // Signature fixed by the spec (§3.5).
@Composable
public fun TelvyText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = TelvyTheme.typography.bodyMedium,
    color: Color = Color.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val textColor = color.takeOrElse { style.color.takeOrElse { LocalContentColor.current } }
    BasicText(
        text = text,
        modifier = modifier,
        style = style.copy(color = textColor),
        overflow = overflow,
        maxLines = maxLines,
    )
}

public enum class TelvyButtonStyle { Primary, Secondary }

/**
 * Focusable, clickable by Enter / DirectionCenter / touch / mouse; exposes `Role.Button` to accessibility.
 * State matrix of designsystem-v2 §3.7: `pill` shape; Primary `primary` / `onPrimary`; Secondary `surfaceVariant` /
 * `onSurface` with an `outline` hairline; hover and press overlays from [TelvyIndication]; focus ring and scale from
 * [focusHighlight] (Remote only); disabled at `states.disabledAlpha`, not focusable, without overlays.
 */
@Composable
public fun TelvyButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: TelvyButtonStyle = TelvyButtonStyle.Primary,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = TelvyTheme.colors
    val shape = TelvyTheme.shapes.pill
    val spacing = TelvyTheme.spacing
    val (background, foreground) = when (style) {
        TelvyButtonStyle.Primary -> colors.primary to colors.onPrimary
        TelvyButtonStyle.Secondary -> colors.surfaceVariant to colors.onSurface
    }
    CompositionLocalProvider(LocalContentColor provides foreground) {
        Row(
            modifier = modifier
                .focusHighlight(shape)
                .alpha(if (enabled) 1f else TelvyTheme.states.disabledAlpha)
                .clip(shape)
                .background(background, shape)
                .then(if (style == TelvyButtonStyle.Secondary) Modifier.hairline(shape) else Modifier)
                .clickable(
                    enabled = enabled,
                    role = Role.Button,
                    interactionSource = null,
                    indication = if (enabled) TelvyIndication(foreground, TelvyTheme.states) else null,
                    onClick = onClick,
                )
                .defaultMinSize(minWidth = 64.dp, minHeight = 40.dp)
                .padding(horizontal = spacing.m, vertical = spacing.s),
            horizontalArrangement = Arrangement.spacedBy(spacing.s, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

/**
 * Focusable, clickable card; exposes `Role.Button` to accessibility. `medium` shape on tonal elevation `Level1`
 * (`surface` + `outline` hairline); hover/press overlays and the focus ring as for [TelvyButton], plus the focus
 * glow on TV in Remote mode (designsystem-v2 §3.7.1; hosting containers use `containerFocusBleed`).
 * [opaqueTopAspectRatio]: the content starts with a full-width opaque area of that aspect ratio (a thumbnail that
 * always draws an image or a placeholder); the `surface` fill is not drawn under it (`telvyElevation`).
 */
@Composable
public fun TelvyCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    opaqueTopAspectRatio: Float? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = TelvyTheme.colors
    val shape = TelvyTheme.shapes.medium
    CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
        Column(
            modifier = modifier
                .focusHighlight(shape, glow = true)
                .clip(shape)
                .telvyElevation(ElevationLevel.Level1, shape, opaqueTopAspectRatio)
                .clickable(
                    role = Role.Button,
                    interactionSource = null,
                    indication = TelvyIndication(colors.onSurface, TelvyTheme.states),
                    onClick = onClick,
                ),
            content = content,
        )
    }
}

/**
 * Selectable chip: exposes `Role.Button` and the `selected` state to accessibility. `pill` shape; default
 * `surface` / `onSurfaceVariant` with an `outline` hairline; selected `primary` / `onPrimary` without a border.
 * Selection is shown only by the fill and focus only by the ring (designsystem-v2 §3.7).
 */
@Composable
public fun TelvyChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = TelvyTheme.colors
    val shape = TelvyTheme.shapes.pill
    val (background, foreground) =
        if (selected) colors.primary to colors.onPrimary else colors.surface to colors.onSurfaceVariant
    TelvyText(
        text = label,
        style = TelvyTheme.typography.labelLarge,
        color = foreground,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .focusHighlight(shape)
            .clip(shape)
            .background(background, shape)
            .then(if (selected) Modifier else Modifier.hairline(shape))
            .selectable(
                selected = selected,
                role = Role.Button,
                interactionSource = null,
                indication = TelvyIndication(foreground, TelvyTheme.states),
                onClick = onClick,
            )
            .padding(horizontal = TelvyTheme.spacing.m, vertical = TelvyTheme.spacing.s),
    )
}

/** `outline` hairline border inside [shape]. */
@Composable
private fun Modifier.hairline(shape: Shape): Modifier =
    border(TelvyTheme.strokes.hairline, TelvyTheme.colors.outline, shape)

/** Full-area loading state with the localized "Loading…" text; reported as an indeterminate progress bar. */
@Composable
public fun TelvyLoading(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate },
        contentAlignment = Alignment.Center,
    ) {
        TelvyText(text = stringResource(Res.string.state_loading), style = TelvyTheme.typography.titleMedium)
    }
}

/**
 * Full-area message (e.g. empty state) with an optional action button and an optional [icon] drawn above the text
 * (cards-and-rows-restyle §3.5; the slot keeps `:core:designsystem` free of an icon set).
 */
@Composable
public fun TelvyMessage(
    text: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxSize().padding(TelvyTheme.spacing.l),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        icon?.invoke()
        TelvyText(text = text, style = TelvyTheme.typography.titleMedium.copy(textAlign = TextAlign.Center))
        if (actionLabel != null && onAction != null) {
            TelvyButton(onClick = onAction) { TelvyText(actionLabel, style = TelvyTheme.typography.labelLarge) }
        }
    }
}

/** Full-area error with a localized default message and a localized "Retry" button. */
@Composable
public fun TelvyError(onRetry: () -> Unit, modifier: Modifier = Modifier, message: String? = null) {
    TelvyMessage(
        text = message ?: stringResource(Res.string.error_generic),
        modifier = modifier,
        actionLabel = stringResource(Res.string.action_retry),
        onAction = onRetry,
    )
}
