package tv.telvy.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.safeContentPadding
import tv.telvy.core.designsystem.component.TelvyCard
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.TvPivot
import tv.telvy.core.designsystem.focus.containerFocusBleed
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.focusBleed
import tv.telvy.core.designsystem.focus.pivotItem
import tv.telvy.core.designsystem.focus.withFocusBleed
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
 * Titled horizontal LazyRow wrapped in dpadFocusGroup(restoreFocus = true). It spans the content area edge to edge
 * (designsystem-v2 §3.5a): the start/end of [contentPadding] (default: the safe area, 48dp on TV) inset the header
 * and the first/last card, and the row draws a focused card's ring and glow up to its own bounds (`focusBleed` with
 * `containerFocusBleed` where the padding is smaller, always vertically; §3.7, §3.7.1). On TV a focused card is
 * pinned at the start padding ([TvPivot]) and the row relays focus requests as its own bounds, so a vertical list
 * pins the whole row, header included.
 * Card width = LocalAdaptiveInfo.minCardWidth; items spaced by LocalAdaptiveInfo.gutter (cards-and-rows-restyle
 * §3.3 R1). The header is a [SectionHeader] with [onShowAll] (phone/desktop); on TV a non-null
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
    contentPadding: PaddingValues = safeContentPadding,
    item: @Composable (T) -> Unit,
) {
    val memory = rememberFocusMemory()
    val info = LocalAdaptiveInfo.current
    val tv = info.deviceType == DeviceType.Tv
    val direction = LocalLayoutDirection.current
    val start = contentPadding.calculateStartPadding(direction)
    val end = contentPadding.calculateEndPadding(direction)
    val cardWidth = info.minCardWidth
    val showAllTile = onShowAll?.takeIf { info.deviceType == DeviceType.Tv && state.items.isNotEmpty() }
    // The row is never wider than the window, and the LazyRow composes only the skeletons that fit (S3), so no
    // BoxWithConstraints subcomposition is needed to size the first page (tv-performance AC-30).
    val firstPageSkeletons = windowCardSlots()
    LocalRowProbe.current?.let { probe -> SideEffect { probe.rows[title] = (probe.rows[title] ?: 0) + 1 } }
    LoadMoreEffect(state, onLoadMore) { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
    Column(modifier.pivotItem(enabled = tv)) {
        SectionHeader(title = title, onShowAll = onShowAll, modifier = Modifier.padding(start = start, end = end))
        Spacer(Modifier.height(sectionHeaderGlowGap()))
        // focusBleed + matching contentPadding: edge cards show their whole focus ring and glow (also above/below,
        // past the cross-axis clip of the scroller), positions unchanged.
        val bleed = containerFocusBleed
        val padding = PaddingValues(start = start, end = end)
        val scrollerPadding = padding.withFocusBleed(bleed)
        TvPivot(leading = scrollerPadding.calculateStartPadding(direction), enabled = tv) {
            LazyRow(
                state = listState,
                contentPadding = scrollerPadding,
                horizontalArrangement = Arrangement.spacedBy(info.gutter),
                modifier = Modifier.fillMaxWidth()
                    .focusBleed(padding, bleed)
                    .focusMemory(memory)
                    .dpadFocusGroup(restoreFocus = true),
            ) {
                rowItems(
                    state, key, cardWidth, memory, showAllTile, title, skeleton, firstPageSkeletons, onRetry, tv, item,
                )
            }
        }
    }
}

@Suppress("LongParameterList")
private fun <T> LazyListScope.rowItems(
    state: PagedList<T>,
    key: (T) -> Any,
    cardWidth: Dp,
    memory: FocusMemory,
    showAllTile: (() -> Unit)?,
    title: String,
    skeleton: CardKind,
    firstPageSkeletons: Int,
    onRetry: () -> Unit,
    tv: Boolean,
    item: @Composable (T) -> Unit,
) {
    items(
        count = state.items.size,
        key = { lazyKey(key(state.items[it])) },
        contentType = { CardContentType },
    ) { index ->
        val value = state.items[index]
        Box(Modifier.width(cardWidth).pivotItem(enabled = tv).rememberFocus(memory, key(value).toString())) {
            item(value)
        }
    }
    if (showAllTile != null) {
        item(key = ShowAllKey, contentType = ShowAllKey) {
            Box(Modifier.width(cardWidth).pivotItem(enabled = tv).rememberFocus(memory, ShowAllKey)) {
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

/**
 * Vertical LazyVerticalGrid with columns = LocalAdaptiveInfo.gridColumns(width − horizontal [contentPadding]), both
 * axes spaced by LocalAdaptiveInfo.gutter (R1). It fills its area edge to edge (designsystem-v2 §3.5a): [contentPadding]
 * (default: the safe area) insets the cells, and `focusBleed` with `containerFocusBleed` keeps the ring and glow
 * unclipped where the padding is smaller (§3.7.1). On TV a focused cell's line is pinned at the top padding
 * ([TvPivot]). Same paging/error/focus rules; loading shows [skeleton] cells (§3.4 S4). [gridState] lets a caller
 * observe the scroll position (the Channel collapsing header, screens-restyle §3.7).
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
    contentPadding: PaddingValues = safeContentPadding,
    gridState: LazyGridState = rememberLazyGridState(),
    item: @Composable (T) -> Unit,
) {
    val memory = rememberFocusMemory()
    val info = LocalAdaptiveInfo.current
    val tv = info.deviceType == DeviceType.Tv
    val direction = LocalLayoutDirection.current
    val offset = if (header != null) 1 else 0
    LoadMoreEffect(state, onLoadMore) { (gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) - offset }
    BoxWithConstraints(modifier) {
        val inner = maxWidth - contentPadding.calculateStartPadding(direction) -
            contentPadding.calculateEndPadding(direction)
        val columns = info.gridColumns(inner)
        val cellWidth = (inner - info.gutter * (columns - 1)) / columns
        val bleed = containerFocusBleed
        val scrollerPadding = contentPadding.withFocusBleed(bleed)
        // The pivot measures from the scroller's own (bleed-grown) bounds, where the cells start at the full padding.
        TvPivot(leading = scrollerPadding.calculateTopPadding(), enabled = tv) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = gridState,
                contentPadding = scrollerPadding,
                horizontalArrangement = Arrangement.spacedBy(info.gutter),
                verticalArrangement = Arrangement.spacedBy(info.gutter),
                modifier = Modifier.focusBleed(contentPadding, bleed)
                    .focusMemory(memory)
                    .dpadFocusGroup(restoreFocus = true),
            ) {
                if (header != null) {
                    item(key = HeaderKey, span = { GridItemSpan(maxLineSpan) }, contentType = HeaderKey) { header() }
                }
                items(
                    count = state.items.size,
                    key = { lazyKey(key(state.items[it])) },
                    contentType = { CardContentType },
                ) { index ->
                    val value = state.items[index]
                    Box(Modifier.pivotItem(enabled = tv).rememberFocus(memory, key(value).toString())) { item(value) }
                }
                val error = state.error
                when {
                    state.isLoading -> {
                        val count = if (state.items.isEmpty()) 2 * columns else columns
                        items(
                            count,
                            key = { "$SkeletonKeyPrefix$it" },
                            contentType = { SkeletonContentType },
                        ) { index -> SkeletonCard(skeleton, Modifier, progressNode = index == 0) }
                    }
                    error != null -> item(
                        key = ErrorKey,
                        span = { GridItemSpan(maxLineSpan) },
                        contentType = ErrorKey,
                    ) {
                        Box(Modifier.fillMaxWidth()) {
                            Box(Modifier.width(cellWidth)) { CardSizedSlot(skeleton) }
                            ErrorState(error, onRetry, Modifier.matchParentSize(), forceCompact = true)
                        }
                    }
                }
            }
        }
    }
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
    val description = "$label, $title"
    TelvyCard(onClick = onClick, modifier = Modifier.semantics { contentDescription = description }) {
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
