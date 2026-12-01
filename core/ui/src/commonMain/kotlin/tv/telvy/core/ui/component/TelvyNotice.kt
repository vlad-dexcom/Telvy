package tv.telvy.core.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.ElevationLevel
import tv.telvy.core.designsystem.theme.TelvyColors
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.telvyElevation
import tv.telvy.core.ui.TelvyIcon

/** The icon a notice of this tone shows when no explicit icon is given; none for [TelvyTone.Neutral]. */
internal val TelvyTone.defaultIcon: TelvyIcon?
    get() = when (this) {
        TelvyTone.Neutral -> null
        TelvyTone.Info -> TelvyIcon.Info
        TelvyTone.Warning -> TelvyIcon.Warning
        TelvyTone.Error -> TelvyIcon.Error
    }

/** Icon and text colour of a tone: `error` for Warning/Error, `onSurfaceVariant` for Info, `onSurface` for Neutral. */
internal fun TelvyTone.contentColor(colors: TelvyColors): Color = when (this) {
    TelvyTone.Neutral -> colors.onSurface
    TelvyTone.Info -> colors.onSurfaceVariant
    TelvyTone.Warning, TelvyTone.Error -> colors.error
}

/**
 * Non-modal, inline message block (screens-restyle §3.1): `telvyElevation(Level2, shapes.medium)`, a decorative tone
 * icon (24 dp, TV 30 dp; [icon] or the tone's [defaultIcon]), [text] never truncated, optional [actions]. It is not a
 * focus target itself and never requests focus; its actions are focusable. [liveRegion] makes it a polite live
 * region. Without actions its text is merged into one semantics node.
 */
@Suppress("LongParameterList") // Signature fixed by screens-restyle §3.1.
@Composable
public fun TelvyNotice(
    text: String,
    modifier: Modifier = Modifier,
    tone: TelvyTone = TelvyTone.Info,
    icon: TelvyIcon? = null,
    liveRegion: Boolean = false,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val spacing = TelvyTheme.spacing
    val color = tone.contentColor(TelvyTheme.colors)
    val glyph = icon ?: tone.defaultIcon
    val tv = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
    Row(
        modifier
            .telvyElevation(ElevationLevel.Level2, TelvyTheme.shapes.medium)
            .semantics(mergeDescendants = actions == null) {
                if (liveRegion) this.liveRegion = LiveRegionMode.Polite
            }
            .padding(spacing.m),
        horizontalArrangement = Arrangement.spacedBy(spacing.m),
        verticalAlignment = Alignment.Top,
    ) {
        if (glyph != null) TelvyIcon(glyph, contentDescription = null, size = if (tv) 30.dp else 24.dp, tint = color)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(spacing.s)) {
            TelvyText(text, style = TelvyTheme.typography.bodyMedium, color = color)
            if (actions != null) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(spacing.s),
                    verticalAlignment = Alignment.CenterVertically,
                    content = actions,
                )
            }
        }
    }
}
