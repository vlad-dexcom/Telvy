package tv.telvy.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.unit.Dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.focus.FocusGlowBleed
import tv.telvy.core.designsystem.theme.TelvyTheme

/**
 * Gap between stacked rows/groups in a vertical list (cards-and-rows-restyle R4a): TV `spacing.xl` (32dp, so 40dp from
 * the last card to the next title line box with the header's 8dp slack: 2.5× the 16dp header→cards gap, proximity);
 * `spacing.m` elsewhere (unchanged).
 */
@Composable
@ReadOnlyComposable
public fun contentGroupGap(): Dp =
    if (LocalAdaptiveInfo.current.deviceType == DeviceType.Tv) TelvyTheme.spacing.xl else TelvyTheme.spacing.m

/**
 * Gap between the panes of a two-pane screen (Search, Settings, Playlist; screens-restyle §3.1a): TV the card gutter
 * (40dp ≥ [FocusGlowBleed], so a focused item's glow never crosses into the other pane); `spacing.l` elsewhere
 * (unchanged).
 */
@Composable
@ReadOnlyComposable
public fun paneGap(): Dp {
    val info = LocalAdaptiveInfo.current
    return if (info.deviceType == DeviceType.Tv) info.gutter else TelvyTheme.spacing.l
}
