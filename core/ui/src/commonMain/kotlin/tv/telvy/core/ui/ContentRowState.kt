package tv.telvy.core.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo

/** Card slots (whole or partial) across the window width: the most a [ContentRow] can show at once. */
@Composable
internal fun windowCardSlots(): Int {
    val info = LocalAdaptiveInfo.current
    val windowWidth = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    return skeletonCount(windowWidth, info.minCardWidth, info.gutter)
}

/**
 * The default [LazyListState] of a [ContentRow]: when the row sits in a prefetching LazyColumn (Home), the column
 * prefetches as many of its cards as fit in the window, not only the default 2, so a row entering the screen does
 * not compose most of its cards in the frame it appears (tv-performance AC-30).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
public fun rememberContentRowState(): LazyListState {
    val slots = windowCardSlots()
    return rememberLazyListState(
        prefetchStrategy = remember(slots) { LazyListPrefetchStrategy(nestedPrefetchItemCount = slots) },
    )
}
