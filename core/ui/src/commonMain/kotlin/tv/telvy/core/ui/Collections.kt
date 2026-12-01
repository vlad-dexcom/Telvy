package tv.telvy.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyLoading
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.focusBleed
import tv.telvy.core.designsystem.theme.TelvyTheme

/** Remaining items that trigger loading of the next page. */
private const val LoadMoreThreshold = 3
private const val StatusItemAspect = 16f / 9f
private const val LoadingKey = "tv.telvy.core.ui:loading"
private const val ErrorKey = "tv.telvy.core.ui:error"
private const val HeaderKey = "tv.telvy.core.ui:header"
private const val RestoreFrames = 10

/**
 * Titled horizontal LazyRow wrapped in dpadFocusGroup(restoreFocus = true), with `focusBleed` on its main axis
 * (designsystem-v2 §3.7). Card width = LocalAdaptiveInfo.minCardWidth.
 * Calls [onLoadMore] when the last 3 items become visible and [state] can load more. Shows TelvyLoading or an
 * inline error item with Retry at the end. Its LazyListState and last focused key are saved (rememberSaveable)
 * so returning from a detail route restores scroll and focus (AC-10).
 */
@Suppress("LongParameterList") // Signature fixed by the spec (features-public §3.2.2).
@Composable
public fun <T> ContentRow(
    title: String,
    state: PagedList<T>,
    key: (T) -> Any,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    item: @Composable (T) -> Unit,
) {
    val listState = rememberLazyListState()
    val memory = rememberFocusMemory()
    val cardWidth = LocalAdaptiveInfo.current.minCardWidth
    LoadMoreEffect(state, onLoadMore) { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
    Column(modifier) {
        TelvyText(
            text = title,
            style = TelvyTheme.typography.titleMedium,
            modifier = Modifier.padding(vertical = TelvyTheme.spacing.s),
        )
        // focusBleed + matching contentPadding: edge cards show their whole focus ring, positions unchanged.
        LazyRow(
            state = listState,
            contentPadding = PaddingValues(horizontal = FocusBleed),
            horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
            modifier = Modifier.fillMaxWidth()
                .focusBleed(horizontal = true)
                .focusMemory(memory)
                .dpadFocusGroup(restoreFocus = true),
        ) {
            items(state.items.size, key = { lazyKey(key(state.items[it])) }) { index ->
                val value = state.items[index]
                Box(Modifier.width(cardWidth).rememberFocus(memory, key(value).toString())) { item(value) }
            }
            statusItem(state, onRetry) { statusKey, content -> item(key = statusKey) { StatusBox(cardWidth, content) } }
        }
    }
}

/** Vertical LazyVerticalGrid with columns = LocalAdaptiveInfo.gridColumns(width); same paging/error/focus rules. */
@Suppress("LongParameterList") // Signature fixed by the spec (features-public §3.2.2).
@Composable
public fun <T> ContentGrid(
    state: PagedList<T>,
    key: (T) -> Any,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    header: (@Composable () -> Unit)? = null,
    item: @Composable (T) -> Unit,
) {
    val gridState = rememberLazyGridState()
    val memory = rememberFocusMemory()
    val info = LocalAdaptiveInfo.current
    val offset = if (header != null) 1 else 0
    LoadMoreEffect(state, onLoadMore) { (gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) - offset }
    BoxWithConstraints(modifier) {
        val spacing = TelvyTheme.spacing
        LazyVerticalGrid(
            columns = GridCells.Fixed(info.gridColumns(maxWidth)),
            state = gridState,
            contentPadding = PaddingValues(vertical = FocusBleed),
            horizontalArrangement = Arrangement.spacedBy(spacing.m),
            verticalArrangement = Arrangement.spacedBy(spacing.m),
            modifier = Modifier.focusBleed(vertical = true).focusMemory(memory).dpadFocusGroup(restoreFocus = true),
        ) {
            if (header != null) item(key = HeaderKey, span = { GridItemSpan(maxLineSpan) }) { header() }
            items(state.items.size, key = { lazyKey(key(state.items[it])) }) { index ->
                val value = state.items[index]
                Box(Modifier.rememberFocus(memory, key(value).toString())) { item(value) }
            }
            statusItem(state, onRetry) { statusKey, content ->
                item(key = statusKey, span = { GridItemSpan(maxLineSpan) }) { StatusBox(info.minCardWidth, content) }
            }
        }
    }
}

/**
 * Lazy-layout key for a caller key: always a String, because Android saves lazy keys in a Bundle and natural keys
 * such as `VideoId` (a value class) are not Bundle-able. The prefix keeps it apart from the status/header keys.
 */
private fun lazyKey(key: Any): String = "item:$key"

/** Adds the trailing loading or error item through [add] (called with its key and content). */
private inline fun statusItem(
    state: PagedList<*>,
    noinline onRetry: () -> Unit,
    add: (key: String, content: @Composable () -> Unit) -> Unit,
) {
    val error = state.error
    when {
        state.isLoading -> add(LoadingKey) { TelvyLoading() }
        error != null -> add(ErrorKey) { ErrorState(error, onRetry) }
    }
}

@Composable
private fun StatusBox(width: Dp, content: @Composable () -> Unit) {
    Box(Modifier.width(width).height(width / StatusItemAspect)) { content() }
}

/** Calls [onLoadMore] whenever the last visible content item is within the last 3 items and [state] can load more. */
@Composable
private fun LoadMoreEffect(state: PagedList<*>, onLoadMore: () -> Unit, lastVisibleIndex: () -> Int) {
    val currentState by rememberUpdatedState(state)
    val currentOnLoadMore by rememberUpdatedState(onLoadMore)
    LaunchedEffect(Unit) {
        snapshotFlow {
            val current = currentState
            current.canLoadMore && lastVisibleIndex() >= current.items.size - LoadMoreThreshold
        }
            .distinctUntilChanged()
            .filter { it }
            .collect { currentOnLoadMore() }
    }
}

/**
 * Last focused item key of a row/grid and when it was focused ([stamp], 0 = never), saved across navigation.
 * A container cannot tell "focus moved to another row" from "the screen was left" (both clear its focus), so on
 * return only the most recently focused container of the restored screen takes focus back.
 */
private class FocusMemory(focusedKey: String?, stamp: Long) {
    var focusedKey by mutableStateOf(focusedKey)
    var stamp by mutableStateOf(stamp)
    val requesters = mutableMapOf<String, FocusRequester>()

    companion object {
        val Saver = listSaver<FocusMemory, Any?>(
            save = { listOf(it.focusedKey, it.stamp) },
            restore = { FocusMemory(it[0] as String?, it[1] as Long) },
        )
    }
}

/**
 * UI-thread only: increasing focus order across containers, the containers restored in the current frame, and the
 * composed containers that currently hold focus.
 */
private object FocusRestore {
    var lastStamp = 0L
    val pending = mutableListOf<FocusMemory>()
    val focused = mutableSetOf<FocusMemory>()
}

@Composable
private fun rememberFocusMemory(): FocusMemory {
    val memory = rememberSaveable(saver = FocusMemory.Saver) { FocusMemory(null, 0L) }
    LaunchedEffect(memory) {
        if (memory.stamp == 0L || memory.focusedKey == null) return@LaunchedEffect
        FocusRestore.lastStamp = maxOf(FocusRestore.lastStamp, memory.stamp)
        FocusRestore.pending += memory
        try {
            // The restored scroll position composes the item within a few frames.
            repeat(RestoreFrames) {
                withFrameNanos { }
                // A row scrolled back into view (e.g. inside a LazyColumn) must not take focus from the row in use.
                if (memory !in FocusRestore.pending || FocusRestore.focused.isNotEmpty()) return@LaunchedEffect
                if (FocusRestore.pending.maxBy { it.stamp } !== memory) return@repeat
                val requester = memory.focusedKey?.let { memory.requesters[it] }
                if (requester != null && requester.requestFocus()) {
                    FocusRestore.pending.clear()
                    return@LaunchedEffect
                }
            }
        } finally {
            FocusRestore.pending -= memory
        }
    }
    DisposableEffect(memory) { onDispose { FocusRestore.focused -= memory } }
    return memory
}

/** Container side of [FocusMemory]: tracks whether focus is currently inside this composed row/grid. */
private fun Modifier.focusMemory(memory: FocusMemory): Modifier = onFocusChanged {
    if (it.hasFocus) FocusRestore.focused += memory else FocusRestore.focused -= memory
}

@Composable
private fun Modifier.rememberFocus(memory: FocusMemory, key: String): Modifier {
    val requester = remember { FocusRequester() }
    DisposableEffect(memory, key) {
        memory.requesters[key] = requester
        onDispose { if (memory.requesters[key] === requester) memory.requesters.remove(key) }
    }
    return focusRequester(requester).onFocusChanged {
        if (it.hasFocus) {
            memory.focusedKey = key
            memory.stamp = ++FocusRestore.lastStamp
        }
    }
}
