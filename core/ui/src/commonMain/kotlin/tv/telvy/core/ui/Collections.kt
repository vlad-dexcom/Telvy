package tv.telvy.core.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyCard
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.focusBleed
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_show_all

/** Remaining items that trigger loading of the next page. */
private const val LoadMoreThreshold = 3
private const val SkeletonKeyPrefix = "tv.telvy.core.ui:skeleton:"
private const val ErrorKey = "tv.telvy.core.ui:error"
private const val HeaderKey = "tv.telvy.core.ui:header"
private const val ShowAllKey = "tv.telvy.core.ui:show_all"
private const val CardContentType = "tv.telvy.core.ui:card"
private const val SkeletonContentType = "tv.telvy.core.ui:skeleton"
private const val RestoreFrames = 10
private val ShowAllIconSize = 48.dp

/**
 * Titled horizontal LazyRow wrapped in dpadFocusGroup(restoreFocus = true), with `focusBleed` on its main axis
 * (designsystem-v2 §3.7). Card width = LocalAdaptiveInfo.minCardWidth; items spaced by LocalAdaptiveInfo.gutter
 * (cards-and-rows-restyle §3.3 R1). The header is a [SectionHeader] with [onShowAll] (phone/desktop); on TV a non-null
 * [onShowAll] adds a trailing "All" tile instead (R2).
 * Calls [onLoadMore] when the last 3 items become visible and [state] can load more. While loading it shows
 * [skeleton] cards (§3.4 S3), on error a card-sized inline error item with Retry (S5). Its LazyListState and last
 * focused key are saved (rememberSaveable) so returning from a detail route restores scroll and focus (AC-10).
 * [listState] (continue-watching addition) lets the caller bring a card into view before focusing it.
 */
@Suppress("LongParameterList", "LongMethod") // Signature fixed by the spec (cards-and-rows-restyle §3.3).
@Composable
public fun <T> ContentRow(
    title: String,
    state: PagedList<T>,
    key: (T) -> Any,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onShowAll: (() -> Unit)? = null,
    skeleton: CardKind = CardKind.Video,
    listState: LazyListState = rememberContentRowState(),
    item: @Composable (T) -> Unit,
) {
    val memory = rememberFocusMemory()
    val info = LocalAdaptiveInfo.current
    val cardWidth = info.minCardWidth
    val showAllTile = onShowAll?.takeIf { info.deviceType == DeviceType.Tv && state.items.isNotEmpty() }
    // The row is never wider than the window, and the LazyRow composes only the skeletons that fit (S3), so no
    // BoxWithConstraints subcomposition is needed to size the first page (tv-performance AC-30).
    val firstPageSkeletons = windowCardSlots()
    LoadMoreEffect(state, onLoadMore) { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
    Column(modifier) {
        SectionHeader(title = title, onShowAll = onShowAll)
        // focusBleed + matching contentPadding: edge cards show their whole focus ring, positions unchanged.
        LazyRow(
            state = listState,
            contentPadding = PaddingValues(horizontal = FocusBleed),
            horizontalArrangement = Arrangement.spacedBy(info.gutter),
            modifier = Modifier.fillMaxWidth()
                .focusBleed(horizontal = true)
                .focusMemory(memory)
                .dpadFocusGroup(restoreFocus = true),
        ) {
            items(state.items.size, key = { lazyKey(key(state.items[it])) }, contentType = { CardContentType }) { index ->
                val value = state.items[index]
                Box(Modifier.width(cardWidth).rememberFocus(memory, key(value).toString())) { item(value) }
            }
            if (showAllTile != null) {
                item(key = ShowAllKey, contentType = ShowAllKey) {
                    Box(Modifier.width(cardWidth).rememberFocus(memory, ShowAllKey)) {
                        ShowAllTile(title, skeleton, showAllTile)
                    }
                }
            }
            val error = state.error
            when {
                state.isLoading -> {
                    val count = if (state.items.isEmpty()) firstPageSkeletons else 1
                    items(count, key = { "$SkeletonKeyPrefix$it" }, contentType = { SkeletonContentType }) { index ->
                        SkeletonCard(skeleton, Modifier.width(cardWidth), progressNode = index == 0)
                    }
                }
                error != null -> item(key = ErrorKey, contentType = ErrorKey) {
                    Box(Modifier.width(cardWidth)) {
                        CardSizedSlot(skeleton)
                        ErrorState(error, onRetry, Modifier.matchParentSize(), forceCompact = true)
                    }
                }
            }
        }
    }
}

/**
 * Vertical LazyVerticalGrid with columns = LocalAdaptiveInfo.gridColumns(width), both axes spaced by
 * LocalAdaptiveInfo.gutter (R1); same paging/error/focus rules; loading shows [skeleton] cells (§3.4 S4).
 */
@Suppress("LongParameterList", "LongMethod") // Signature fixed by the spec (cards-and-rows-restyle §3.3).
@Composable
public fun <T> ContentGrid(
    state: PagedList<T>,
    key: (T) -> Any,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    header: (@Composable () -> Unit)? = null,
    skeleton: CardKind = CardKind.Video,
    item: @Composable (T) -> Unit,
) {
    val gridState = rememberLazyGridState()
    val memory = rememberFocusMemory()
    val info = LocalAdaptiveInfo.current
    val offset = if (header != null) 1 else 0
    LoadMoreEffect(state, onLoadMore) { (gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) - offset }
    BoxWithConstraints(modifier) {
        val columns = info.gridColumns(maxWidth)
        val cellWidth = (maxWidth - info.gutter * (columns - 1)) / columns
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            contentPadding = PaddingValues(vertical = FocusBleed),
            horizontalArrangement = Arrangement.spacedBy(info.gutter),
            verticalArrangement = Arrangement.spacedBy(info.gutter),
            modifier = Modifier.focusBleed(vertical = true).focusMemory(memory).dpadFocusGroup(restoreFocus = true),
        ) {
            if (header != null) {
                item(key = HeaderKey, span = { GridItemSpan(maxLineSpan) }, contentType = HeaderKey) { header() }
            }
            items(state.items.size, key = { lazyKey(key(state.items[it])) }, contentType = { CardContentType }) { index ->
                val value = state.items[index]
                Box(Modifier.rememberFocus(memory, key(value).toString())) { item(value) }
            }
            val error = state.error
            when {
                state.isLoading -> {
                    val count = if (state.items.isEmpty()) 2 * columns else columns
                    items(count, key = { "$SkeletonKeyPrefix$it" }, contentType = { SkeletonContentType }) { index ->
                        SkeletonCard(skeleton, Modifier, progressNode = index == 0)
                    }
                }
                error != null -> item(key = ErrorKey, span = { GridItemSpan(maxLineSpan) }, contentType = ErrorKey) {
                    Box(Modifier.fillMaxWidth()) {
                        Box(Modifier.width(cellWidth)) { CardSizedSlot(skeleton) }
                        ErrorState(error, onRetry, Modifier.matchParentSize(), forceCompact = true)
                    }
                }
            }
        }
    }
}

/** Card slots (whole or partial) across the window width: the most a [ContentRow] can show at once. */
@Composable
private fun windowCardSlots(): Int {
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

/**
 * Lazy-layout key for a caller key: always a String, because Android saves lazy keys in a Bundle and natural keys
 * such as `VideoId` (a value class) are not Bundle-able. The prefix keeps it apart from the status/header keys.
 */
private fun lazyKey(key: Any): String = "item:$key"

/** Invisible, semantics-free [SkeletonCardContent]: gives a slot exactly the bounds of a [kind] card. */
@Composable
private fun CardSizedSlot(kind: CardKind) {
    Column(Modifier.fillMaxWidth().alpha(0f).clearAndSetSemantics { }) { SkeletonCardContent(kind) }
}

/**
 * TV "All" tile (R2): a TelvyCard with the bounds of a [kind] card, a centred ChevronRight and `action_show_all`;
 * content description = `action_show_all` + ", " + [title].
 */
@Composable
private fun ShowAllTile(title: String, kind: CardKind, onClick: () -> Unit) {
    val label = stringResource(Res.string.action_show_all)
    TelvyCard(onClick = onClick, modifier = Modifier.semantics { contentDescription = "$label, $title" }) {
        Box(contentAlignment = Alignment.Center) {
            CardSizedSlot(kind)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                TelvyIcon(
                    TelvyIcon.ChevronRight,
                    contentDescription = null,
                    size = ShowAllIconSize,
                    tint = TelvyTheme.colors.onSurfaceVariant,
                )
                TelvyText(label, style = TelvyTheme.typography.titleMedium, maxLines = 1)
            }
        }
    }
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
 * Last focused key of one container (row, grid, button group) and when it was focused ([stamp], 0 = never), saved
 * across navigation; the most recently focused container restores (tv-home-hero §3.4). A container cannot tell
 * "focus moved to another container" from "the screen was left" (both clear its focus), so on return only the most
 * recently focused container of the restored screen takes focus back. Create it with [rememberFocusMemory]; use
 * [focusMemory] on the container and [rememberFocus] on each focusable child.
 */
@Stable
public class FocusMemory internal constructor(focusedKey: String?, stamp: Long) {
    internal var focusedKey by mutableStateOf(focusedKey)
    internal var stamp by mutableStateOf(stamp)
    internal val requesters = mutableMapOf<String, FocusRequester>()

    internal companion object {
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

/** A [FocusMemory] saved with `rememberSaveable`; on return it restores focus if it was focused most recently. */
@Composable
public fun rememberFocusMemory(): FocusMemory {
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

/** Container side of [FocusMemory]: tracks whether focus is currently inside this container. */
public fun Modifier.focusMemory(memory: FocusMemory): Modifier = onFocusChanged {
    if (it.hasFocus) FocusRestore.focused += memory else FocusRestore.focused -= memory
}

/** Item side of [FocusMemory]: registers a focusable child under [key] and records it when focused. */
@Composable
public fun Modifier.rememberFocus(memory: FocusMemory, key: String): Modifier {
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
