package tv.telvy.core.ui.component

import tv.telvy.core.designsystem.adaptive.AdaptiveInfo
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass

/** Where a [TelvySheet] appears (screens-restyle §3.1). */
public enum class TelvySheetPlacement { SidePanel, BottomSheet }

/** Phone with Compact width → BottomSheet; everything else (TV, Desktop, Phone Medium/Expanded) → SidePanel. */
public fun AdaptiveInfo.sheetPlacement(): TelvySheetPlacement =
    if (deviceType == DeviceType.Phone && windowSizeClass.width == WindowWidthSizeClass.Compact) {
        TelvySheetPlacement.BottomSheet
    } else {
        TelvySheetPlacement.SidePanel
    }
