@file:Suppress("TooManyFunctions") // The row, its menu and dialog, and their focus helpers.

package tv.telvy.feature.home

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_cancel
import tv.telvy.core.resources.action_retry
import tv.telvy.core.resources.continue_watching_remove
import tv.telvy.core.resources.continue_watching_remove_account
import tv.telvy.core.resources.continue_watching_remove_confirm
import tv.telvy.core.resources.continue_watching_remove_failed
import tv.telvy.core.resources.continue_watching_remove_guest
import tv.telvy.core.resources.continue_watching_remove_title
import tv.telvy.core.resources.continue_watching_removing
import tv.telvy.core.resources.home_continue_watching
import tv.telvy.core.ui.ContentRow
import tv.telvy.core.ui.LocalVideoBranding
import tv.telvy.core.ui.PagedList
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.VideoCard
import tv.telvy.core.ui.component.CardMenu
import tv.telvy.core.ui.component.CardRef
import tv.telvy.core.ui.component.ItemMenuAction
import tv.telvy.core.ui.component.TelvyDialog
import tv.telvy.core.ui.component.TelvyDialogActions
import tv.telvy.core.ui.component.TelvyNotice
import tv.telvy.core.ui.component.TelvyTone
import tv.telvy.core.ui.component.VideoCardMenuOverlay
import tv.telvy.core.ui.component.videoCardMenu
import tv.telvy.core.ui.rememberContentRowState
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.ContinueWatchingItem
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Initial focus waits at most this long after the first feed row became focusable (continue-watching §3.5). */
internal val RowSettleWait: Duration = 1.seconds

/** The confirm button of the removal dialog is disabled this long after the dialog appears (§3.5). */
internal val ConfirmGuard: Duration = 500.milliseconds

private const val ContinueWatchingContentType = "tv.telvy.feature.home:continue_watching"

/**
 * Saved UI state of Home's card menus (video-card-menu §3.3; continue-watching §3.5): the open menu of any Home video
 * card ([menu]) and the Continue watching focus targets to return to. Only video IDs and indices, never an item, a
 * removal or a token.
 */
@Stable
internal class CardMenuUi(val menu: CardMenu = CardMenu()) {
    /** The Continue watching card that opened the menu or the dialog: focus returns to it once both are closed. */
    var returnId by mutableStateOf<String?>(null)
    var returnIndex by mutableIntStateOf(0)

    /** The Continue watching card that opened another route (player, channel): Back returns to it (or its index). */
    var routeId by mutableStateOf<String?>(null)
    var routeIndex by mutableIntStateOf(0)

    fun returnTo(video: VideoId, index: Int) {
        returnId = video.value
        returnIndex = index
    }

    companion object {
        val Saver = listSaver<CardMenuUi, Any?>(
            save = { ui ->
                listOf(with(CardMenu.Saver) { save(ui.menu) }, ui.returnId, ui.returnIndex, ui.routeId, ui.routeIndex)
            },
            restore = { saved ->
                val menu = saved[0]?.let { CardMenu.Saver.restore(it) } ?: CardMenu()
                CardMenuUi(menu).apply {
                    returnId = saved[1] as String?
                    returnIndex = saved[2] as Int
                    routeId = saved[3] as String?
                    routeIndex = saved[4] as Int
                }
            },
        )
    }
}

/** Focus targets of one Home composition (TV, Desktop with keyboard focus; continue-watching §3.5 "Focus"). */
@Stable
internal class HomeFocus {
    var phone = false
    lateinit var scope: CoroutineScope

    /** First card of the first feed row: Down from the Continue watching row, and the row-hidden fallback. */
    val firstFeedCard = FocusRequester()
    var firstFeedAttached by mutableStateOf(false)
    val initialFeed = FocusRequester()
    val initialRow = FocusRequester()
    val refresh = FocusRequester()

    /** Home's content group: entering it focuses its first focusable child (e.g. the empty state's action). */
    val content = FocusRequester()

    /** The composed Continue watching cards. */
    val cards = mutableMapOf<VideoId, FocusRequester>()
    var rowList: LazyListState? = null
    var list: LazyListState? = null

    /** The last focused Continue watching card and its index; whether focus is inside the row. */
    var lastCard: Pair<VideoId, Int>? = null
    var rowFocused = false

    /** The element a D-pad entry into Home restores. */
    var entryTarget: FocusRequester? = null

    fun enter(row: ContinueWatchingRow?) {
        if (entryTarget?.let { runCatching { it.requestFocus() }.getOrDefault(false) } == true) return
        val first = row?.items?.firstOrNull()?.let { cards[it.video.id] }
            ?: firstFeedCard.takeIf { firstFeedAttached }
        first?.let { runCatching { it.requestFocus() } }
    }

    /**
     * Focus after the menu, the dialog or the player closed, or after the focused card left the row: the card of
     * [video] if it is still there, else the card now at [index], else the new last card; with the row gone, the
     * first card of the next row, else Refresh.
     */
    suspend fun restore(video: String, index: Int, items: List<ContinueWatchingItem>) {
        if (phone) return
        withFrameNanos { }
        val at = items.indexOfFirst { it.video.id.value == video }
        when {
            at >= 0 -> focusCard(at, items)
            items.isNotEmpty() -> focusCard(index.coerceIn(0, items.lastIndex), items)
            else -> focusAfterRow()
        }
    }

    private suspend fun focusCard(index: Int, items: List<ContinueWatchingItem>) {
        val state = rowList
        if (state != null && state.layoutInfo.visibleItemsInfo.none { it.index == index }) state.scrollToItem(index)
        val id = items[index].video.id
        repeat(RestoreFrames) {
            withFrameNanos { }
            val card = cards[id]
            if (card != null && runCatching { card.requestFocus() }.getOrDefault(false)) return
        }
    }

    private suspend fun focusAfterRow() {
        repeat(RestoreFrames) {
            withFrameNanos { }
            if (firstFeedAttached && runCatching { firstFeedCard.requestFocus() }.getOrDefault(false)) return
        }
        list?.let { state -> state.scrollToItem((state.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) }
        repeat(RestoreFrames) {
            withFrameNanos { }
            if (runCatching { refresh.requestFocus() }.getOrDefault(false)) return
        }
        runCatching { content.requestFocus() }
    }

    private companion object {
        const val RestoreFrames = 5
    }
}

/**
 * What the rows of one Home composition need to know about the Continue watching row. Re-created on each Home
 * composition; a stable data class, so an equal context keeps the rows' and cards' lambdas (tv-performance AC-32).
 */
@Suppress("LongParameterList") // A plain holder of the composition's values.
@Stable
internal data class RowContext(
    val row: ContinueWatchingRow?,
    val viewModel: HomeViewModel,
    val ui: CardMenuUi,
    val focus: HomeFocus,
    /** No chips and no notice above the row: Up from it goes nowhere. */
    val guest: Boolean,
    /** Initial focus goes to the row's first card. */
    val cwInitial: Boolean,
    /** Initial focus goes to the first card of the first feed row (no row, and it settled or the wait is over). */
    val feedInitial: Boolean,
    val onOpenVideo: (VideoId) -> Unit,
)

/** True once [RowSettleWait] has passed since the first feed card became focusable. */
@Composable
internal fun rememberSettleWait(focus: HomeFocus): Boolean {
    var over by remember { mutableStateOf(false) }
    LaunchedEffect(focus.firstFeedAttached) {
        if (focus.firstFeedAttached && !over) {
            delay(RowSettleWait)
            over = true
        }
    }
    return over
}

/** Focus returns after the menu/dialog and after the player (continue-watching §3.5 "Focus"). */
@Composable
internal fun ContinueWatchingFocusEffects(ctx: RowContext, state: HomeUiState) {
    val ui = ctx.ui
    val focus = ctx.focus
    focus.scope = rememberCoroutineScope()
    val items by rememberUpdatedState(ctx.row?.items.orEmpty())
    val modalOpen = ui.menu.open != null || state.removalPrompt != null
    // Launched on the composition's scope: clearing returnId must not cancel the restore it starts.
    LaunchedEffect(ui.returnId, modalOpen) {
        val video = ui.returnId ?: return@LaunchedEffect
        if (modalOpen) return@LaunchedEffect
        ui.returnId = null
        val index = ui.returnIndex
        focus.scope.launch { focus.restore(video, index, items) }
    }
    // Back from the player or the channel: the invoking card, wherever the source moved it, or the "after removal"
    // fallback.
    LaunchedEffect(Unit) {
        val video = ui.routeId ?: return@LaunchedEffect
        ui.routeId = null
        focus.restore(video, ui.routeIndex, items)
    }
    // The focused card left the row (e.g. a finished video dropped by the source while Home is shown).
    LaunchedEffect(ctx.row?.items) {
        val (video, index) = focus.lastCard ?: return@LaunchedEffect
        if (focus.rowFocused && !modalOpen && items.none { it.video.id == video }) {
            focus.scope.launch { focus.restore(video.value, index, items) }
        }
    }
}

/**
 * Registers the Home list and keeps it at its top when the Continue watching row arrives while it is there (a row
 * that arrives later never moves focus, §3.5).
 */
@Composable
internal fun HomeListEffects(ctx: RowContext, listState: LazyListState) {
    SideEffect { ctx.focus.list = listState }
    val rowKey by rememberUpdatedState(ctx.row?.key)
    var wasTop by remember { mutableStateOf(listState.atTop()) }
    var hadRow by remember { mutableStateOf(ctx.row != null) }
    LaunchedEffect(listState) {
        snapshotFlow {
            if (rowKey == null) listState.atTop() else null
        }.filterNotNull().collect { wasTop = it }
    }
    LaunchedEffect(ctx.row != null) {
        val shown = ctx.row != null
        if (shown && !hadRow && wasTop) listState.scrollToItem(0)
        hadRow = shown
    }
}

private fun LazyListState.atTop(): Boolean = firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0

/** The Continue watching row as a Home list item: key = the row key, one content type. */
internal fun LazyListScope.continueWatchingItem(ctx: RowContext) {
    val row = ctx.row ?: return
    item(key = row.key, contentType = ContinueWatchingContentType) { ContinueWatchingRowContent(row, ctx) }
}

/** `ContentRow` of `VideoCard`s with their progress bar, no "All", no paging; each card has the item menu. */
@Composable
internal fun ContinueWatchingRowContent(row: ContinueWatchingRow, ctx: RowContext) {
    val paged = remember(row.items) { PagedList(row.items, isLoading = false, error = null, endReached = true) }
    val rowList = rememberContentRowState()
    val focus = ctx.focus
    SideEffect { focus.rowList = rowList }
    val items by rememberUpdatedState(row.items)
    ContentRow(
        title = stringResource(Res.string.home_continue_watching),
        state = paged,
        key = { it.video.id.value },
        onLoadMore = {},
        onRetry = {},
        modifier = Modifier.testTag(HomeTags.CONTINUE_WATCHING).onFocusChanged {
            focus.rowFocused = it.hasFocus
            val last = focus.lastCard
            // Focus left with the card itself (dropped by the source): the "after removal" rule.
            if (!it.hasFocus && last != null && items.none { item -> item.video.id == last.first }) {
                focus.scope.launch { focus.restore(last.first.value, last.second, items) }
            }
        },
        listState = rowList,
    ) { item ->
        val id = item.video.id
        val index = row.items.indexOf(item)
        val ui = ctx.ui
        VideoCard(
            video = item.video,
            onClick = {
                ui.routeId = id.value
                ui.routeIndex = index
                ctx.onOpenVideo(id)
            },
            progress = item.progress.fraction,
            modifier = Modifier.testTag(HomeTags.continueWatchingCard(id))
                .continueWatchingCard(ctx, id, index)
                .videoCardMenu(
                    menu = ui.menu,
                    host = ctx.viewModel,
                    container = row.key,
                    video = item.video,
                    index = index,
                    extraActions = rememberRemoveAction(ctx, id, index),
                    // Focus returns through returnId (also after the removal dialog).
                    restoreFocus = false,
                    onOpen = { ui.returnTo(id, index) },
                ),
        )
    }
}

@Composable
private fun Modifier.continueWatchingCard(ctx: RowContext, id: VideoId, index: Int): Modifier {
    val focus = ctx.focus
    val own = remember { FocusRequester() }
    DisposableEffect(focus, id) {
        focus.cards[id] = own
        onDispose { if (focus.cards[id] === own) focus.cards.remove(id) }
    }
    val first = index == 0
    return this
        .focusRequester(own)
        .then(if (first && ctx.cwInitial) Modifier.initialFocus(focus.initialRow) else Modifier)
        .focusProperties {
            if (ctx.guest) up = FocusRequester.Cancel
            if (focus.firstFeedAttached) down = focus.firstFeedCard
        }
        .onFocusChanged {
            if (it.isFocused) {
                focus.entryTarget = own
                focus.lastCard = id to index
            }
        }
}

/** "Remove from watch history" (continue-watching §3.5): last in a Continue watching card's menu. */
@Composable
internal fun rememberRemoveAction(ctx: RowContext, id: VideoId, index: Int): List<ItemMenuAction> {
    val label = stringResource(Res.string.continue_watching_remove)
    val viewModel = ctx.viewModel
    val ui = ctx.ui
    return remember(label, viewModel, ui, id, index) {
        listOf(
            ItemMenuAction(label, TelvyIcon.Delete) {
                ui.returnTo(id, index)
                viewModel.requestRemoval(id)
            },
        )
    }
}

/** The open card menu (any Home row; video-card-menu §3.3) and the removal dialog. */
@Composable
internal fun BoxScope.HomeOverlays(ctx: RowContext, state: HomeUiState, onOpenChannel: (ChannelId) -> Unit) {
    val ui = ctx.ui
    val row = state.continueWatching
    val open = ui.menu.open
    val cwItem = row?.takeIf { open != null && it.key == open.container }?.items
        ?.indexOfFirst { it.video.id.value == open?.video }?.takeIf { it >= 0 }
    val video = if (cwItem != null) row.items[cwItem].video else state.openFeedVideo(open)
    val extra = if (cwItem != null) {
        rememberRemoveAction(ctx, row.items[cwItem].video.id, cwItem)
    } else {
        emptyList()
    }
    VideoCardMenuOverlay(
        menu = ui.menu,
        video = video,
        target = state.channelTarget,
        toOpen = state.channelToOpen,
        host = ctx.viewModel,
        onOpenChannel = onOpenChannel,
        extraActions = extra,
        onNavigate = { card ->
            // Back from the channel: a Continue watching card returns through the player's mechanism (§3.4).
            if (card != null && card.container == row?.key) {
                ui.routeId = card.video
                ui.routeIndex = card.index
            }
        },
        fallbackFocus = { ctx.focus.enter(state.continueWatching) },
    )
    state.removalPrompt?.let { RemovalDialog(it, ctx.viewModel) }
}

/** The open menu's video in a feed row of [container] (public sections when guest/fallback, else personal rows). */
private fun HomeUiState.openFeedVideo(card: CardRef?): Video? {
    card ?: return null
    val personal = personal
    return if (personal == null) {
        sections.firstOrNull { it.category.name == card.container }?.items?.items
            ?.firstOrNull { it.id.value == card.video }
    } else {
        personal.rows.firstOrNull { it.key == card.container }?.items?.items
            ?.firstNotNullOfOrNull { entry ->
                (entry.item as? ContentItem.VideoItem)?.video?.takeIf { it.id.value == card.video }
            }
    }
}

/**
 * The confirm dialog (§3.5): Cancel focused, the confirm button disabled for [ConfirmGuard]; while the removal runs
 * both buttons are disabled and Back does nothing; a failure shows the error notice and Retry.
 */
@Composable
private fun RemovalDialog(prompt: RemovalPrompt, viewModel: HomeViewModel) {
    val cancel = remember { FocusRequester() }
    var guarded by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(ConfirmGuard)
        guarded = false
    }
    // Cancel was disabled while the removal ran: focus goes back to it.
    LaunchedEffect(prompt.inProgress) { if (!prompt.inProgress) runCatching { cancel.requestFocus() } }
    val title = brandedTitle(prompt.item.video).ellipsized(BodyTitleChars)
    val body = if (prompt.signedIn) {
        Res.string.continue_watching_remove_account
    } else {
        Res.string.continue_watching_remove_guest
    }
    val confirm = when {
        prompt.inProgress -> Res.string.continue_watching_removing
        prompt.error != null -> Res.string.action_retry
        else -> Res.string.continue_watching_remove_confirm
    }
    TelvyDialog(
        title = stringResource(Res.string.continue_watching_remove_title),
        defaultFocus = cancel,
        onDismissRequest = viewModel::dismissRemoval,
        modifier = Modifier.testTag(HomeTags.REMOVAL_DIALOG),
        dismissOnBack = !prompt.inProgress,
        notice = if (prompt.error != null) {
            {
                TelvyNotice(
                    text = stringResource(Res.string.continue_watching_remove_failed),
                    modifier = Modifier.testTag(HomeTags.REMOVAL_ERROR),
                    tone = TelvyTone.Error,
                    liveRegion = true,
                )
            }
        } else {
            null
        },
        body = {
            TelvyText(
                stringResource(body, title),
                style = TelvyTheme.typography.bodyLarge,
                color = TelvyTheme.colors.onSurfaceVariant,
            )
        },
    ) {
        TelvyDialogActions(
            dismissLabel = stringResource(Res.string.action_cancel),
            onDismiss = viewModel::dismissRemoval,
            dismissModifier = Modifier.focusRequester(cancel).testTag(HomeTags.REMOVAL_CANCEL),
            confirmLabel = stringResource(confirm),
            onConfirm = viewModel::confirmRemoval,
            confirmModifier = Modifier.testTag(HomeTags.REMOVAL_CONFIRM),
            confirmTone = TelvyTone.Error,
            confirmEnabled = !guarded && !prompt.inProgress,
            dismissEnabled = !prompt.inProgress,
        )
    }
}

/** At most [max] characters, the last one an ellipsis: a long title must not push the dialog's buttons away. */
internal fun String.ellipsized(max: Int): String = if (length <= max) this else take(max - 1).trimEnd() + "…"

private const val BodyTitleChars = 80

/** The DeArrow title when it is there, else YouTube's (third-party §3.6.3). */
@Composable
private fun brandedTitle(video: Video): String {
    val provider = LocalVideoBranding.current
    val branding by produceState(initialValue = null as String?, video.id, provider) {
        value = provider.branding(video.id)?.title
    }
    return branding ?: video.title
}
