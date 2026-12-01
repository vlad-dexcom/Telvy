package tv.telvy.app

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset

/**
 * Safe-area padding that `TelvyApp` hands to Home instead of padding the Home destination (tv-home-hero §3.5,
 * §7 decision 5). Zero for every other destination, which keeps today's padding.
 */
internal val LocalHomeContentPadding: ProvidableCompositionLocal<PaddingValues> =
    staticCompositionLocalOf { PaddingValues(0.dp) }

/** Whether the update banner above Home is shown; it then takes the top safe-area inset itself. */
internal class HomePadding {
    var bannerShown by mutableStateOf(false)

    /** [padding] for Home's foreground, without the top inset when the banner above already took it. */
    @Composable
    fun below(padding: PaddingValues): PaddingValues {
        val direction = LocalLayoutDirection.current
        return PaddingValues(
            start = padding.calculateStartPadding(direction),
            top = if (bannerShown) 0.dp else padding.calculateTopPadding(),
            end = padding.calculateEndPadding(direction),
            bottom = padding.calculateBottomPadding(),
        )
    }
}

/**
 * The banner keeps its safe-area padding (start, top, end) above Home; an empty banner takes no space and leaves
 * the top inset to Home.
 */
internal fun Modifier.homeBannerPadding(padding: PaddingValues, state: HomePadding): Modifier =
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

/** Android: false on low-RAM devices (`ActivityManager.isLowRamDevice`); Desktop: true (§3.5, §7 decision 7). */
@Composable
internal expect fun rememberBackdropFollowsFocus(): Boolean
