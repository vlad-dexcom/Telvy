package tv.telvy.core.designsystem.adaptive

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.floor
import kotlin.math.max

public enum class NavigationLayout { BottomBar, NavigationRail, SideMenu }

@Immutable
public data class AdaptiveInfo(
    val deviceType: DeviceType,
    val windowSizeClass: WindowSizeClass,
    val navigationLayout: NavigationLayout,
    /**
     * Safe content padding; on TV includes overscan (48dp horizontal, 27dp vertical). Scrolling content applies it as
     * `contentPadding`, never as an outer padding, so it scrolls up to the screen edge (designsystem-v2 §3.5a); inside
     * the NavHost read [safeContentPadding].
     */
    val contentPadding: PaddingValues,
    /**
     * Minimum width of a grid/row card for this device. TV 224dp: with the 72dp rail and 48dp safe area, three cards
     * and a 48dp peek of the fourth fit a row (designsystem-v2 §3.5, cards-and-rows-restyle R1).
     */
    val minCardWidth: Dp,
    /** Gutter between cards in rows and grids (designsystem-v2 §3.5): Phone 12dp, Desktop 24dp, Tv 40dp. */
    val gutter: Dp,
) {
    /** `max(1, floor(availableWidth / minCardWidth))`. */
    public fun gridColumns(availableWidth: Dp): Int = max(1, floor(availableWidth / minCardWidth).toInt())

    public companion object {
        private val TvOverscan = PaddingValues(horizontal = 48.dp, vertical = 27.dp)
        private val NoPadding = PaddingValues(0.dp)

        /** Pure function; all layout rules live here. */
        public fun of(deviceType: DeviceType, width: Dp, height: Dp): AdaptiveInfo {
            val sizeClass = WindowSizeClass.calculate(width, height)
            return AdaptiveInfo(
                deviceType = deviceType,
                windowSizeClass = sizeClass,
                navigationLayout = navigationLayout(deviceType, sizeClass.width),
                contentPadding = if (deviceType == DeviceType.Tv) TvOverscan else NoPadding,
                minCardWidth = when (deviceType) {
                    DeviceType.Tv -> 224.dp
                    DeviceType.Phone -> 160.dp
                    DeviceType.Desktop -> 220.dp
                },
                gutter = when (deviceType) {
                    DeviceType.Tv -> 40.dp
                    DeviceType.Phone -> 12.dp
                    DeviceType.Desktop -> 24.dp
                },
            )
        }

        private fun navigationLayout(deviceType: DeviceType, width: WindowWidthSizeClass): NavigationLayout =
            when {
                deviceType == DeviceType.Tv -> NavigationLayout.SideMenu
                deviceType == DeviceType.Phone && width == WindowWidthSizeClass.Compact -> NavigationLayout.BottomBar
                deviceType == DeviceType.Desktop && width == WindowWidthSizeClass.Expanded -> NavigationLayout.SideMenu
                else -> NavigationLayout.NavigationRail
            }
    }
}

/** Used outside [tv.telvy.core.designsystem.theme.TelvyRoot] (previews, isolated tests): a 360×640dp phone. */
internal val DefaultAdaptiveInfo: AdaptiveInfo = AdaptiveInfo.of(DeviceType.Phone, 360.dp, 640.dp)

/** Provided by `TelvyRoot` from the measured window; defaults to a compact phone (360×640dp) outside it. */
public val LocalAdaptiveInfo: ProvidableCompositionLocal<AdaptiveInfo> = compositionLocalOf { DefaultAdaptiveInfo }
