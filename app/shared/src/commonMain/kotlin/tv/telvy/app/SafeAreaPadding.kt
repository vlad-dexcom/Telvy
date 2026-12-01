package tv.telvy.app

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.offset

/**
 * The gap between the update banner and the destination below it (screens-restyle, app-shells §3.2a), never more
 * than the top safe-area inset it replaces (0 on phone/desktop, so nothing changes there).
 */
internal val BannerContentGap = 16.dp

/**
 * The shell never pads a destination (app-shells §3.2a): it hands the safe area to the destination as
 * `LocalSafeContentPadding`, and each screen applies it as `contentPadding` so its lists scroll edge to edge.
 * [bannerShown]: whether the update banner above the destination is shown; it then takes the top inset itself.
 */
internal class SafeAreaPadding {
    var bannerShown by mutableStateOf(false)

    /** [padding] for the destination, with the top inset replaced by [BannerContentGap] below a shown banner. */
    @Composable
    fun below(padding: PaddingValues): PaddingValues {
        val direction = LocalLayoutDirection.current
        val top = padding.calculateTopPadding()
        return PaddingValues(
            start = padding.calculateStartPadding(direction),
            top = if (bannerShown) min(top, BannerContentGap) else top,
            end = padding.calculateEndPadding(direction),
            bottom = padding.calculateBottomPadding(),
        )
    }
}

/**
 * The banner keeps its safe-area padding (start, top, end) above the destination; an empty banner takes no space and
 * leaves the top inset to the destination.
 */
internal fun Modifier.bannerPadding(padding: PaddingValues, state: SafeAreaPadding): Modifier =
    layout { measurable, constraints ->
        val start = padding.calculateLeftPadding(layoutDirection).roundToPx()
        val end = padding.calculateRightPadding(layoutDirection).roundToPx()
        val top = padding.calculateTopPadding().roundToPx()
        val placeable = measurable.measure(constraints.offset(horizontal = -(start + end)))
        val shown = placeable.height > 0
        state.bannerShown = shown
        if (!shown) {
            layout(constraints.minWidth, 0) {}
        } else {
            layout(placeable.width + start + end, placeable.height + top) { placeable.place(start, top) }
        }
    }
