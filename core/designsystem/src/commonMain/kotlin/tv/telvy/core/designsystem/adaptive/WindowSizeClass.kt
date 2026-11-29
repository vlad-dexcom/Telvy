package tv.telvy.core.designsystem.adaptive

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Compact < 600dp, Medium < 840dp, Expanded >= 840dp. */
public enum class WindowWidthSizeClass { Compact, Medium, Expanded }

/** Compact < 480dp, Medium < 900dp, Expanded >= 900dp. */
public enum class WindowHeightSizeClass { Compact, Medium, Expanded }

@Immutable
public data class WindowSizeClass(val width: WindowWidthSizeClass, val height: WindowHeightSizeClass) {
    public companion object {
        private val MediumWidth = 600.dp
        private val ExpandedWidth = 840.dp
        private val MediumHeight = 480.dp
        private val ExpandedHeight = 900.dp

        public fun calculate(width: Dp, height: Dp): WindowSizeClass = WindowSizeClass(
            width = when {
                width < MediumWidth -> WindowWidthSizeClass.Compact
                width < ExpandedWidth -> WindowWidthSizeClass.Medium
                else -> WindowWidthSizeClass.Expanded
            },
            height = when {
                height < MediumHeight -> WindowHeightSizeClass.Compact
                height < ExpandedHeight -> WindowHeightSizeClass.Medium
                else -> WindowHeightSizeClass.Expanded
            },
        )
    }
}
