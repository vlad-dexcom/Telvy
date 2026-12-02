@file:Suppress("TooManyFunctions") // Home content and focus helpers.

package tv.telvy.feature.home

import tv.telvy.core.ui.component.NoVideoMenuActions
import tv.telvy.core.ui.component.LocalVideoMenuActions
import tv.telvy.core.ui.component.ItemMenuAction
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass
import tv.telvy.core.designsystem.adaptive.safeContentPadding
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyChip
import tv.telvy.core.designsystem.component.TelvyLoading
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.TvPivot
import tv.telvy.core.designsystem.focus.containerFocusBleed
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.focusBleed
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.focus.scrollerChrome
import tv.telvy.core.designsystem.focus.withFocusBleed
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_refresh
import tv.telvy.core.resources.action_retry
import tv.telvy.core.resources.home_category_gaming
import tv.telvy.core.resources.home_category_live
import tv.telvy.core.resources.home_category_movies_and_trailers
import tv.telvy.core.resources.home_category_music
import tv.telvy.core.resources.home_category_podcasts
import tv.telvy.core.resources.home_chip_for_you
import tv.telvy.core.resources.home_empty
import tv.telvy.core.resources.home_notice_empty
import tv.telvy.core.resources.home_notice_sign_in_again
import tv.telvy.core.resources.home_notice_unavailable
import tv.telvy.core.resources.home_personal_recommended
import tv.telvy.core.resources.home_topic_gaming
import tv.telvy.core.resources.home_topic_music
import tv.telvy.core.resources.home_topic_news
import tv.telvy.core.resources.home_topic_sports
import tv.telvy.core.resources.library_sign_in
import tv.telvy.core.resources.state_loading
import tv.telvy.core.ui.ChannelCard
import tv.telvy.core.ui.ContentRow
import tv.telvy.core.ui.EmptyState
import tv.telvy.core.ui.ErrorState
import tv.telvy.core.ui.PlaylistCard
import tv.telvy.core.ui.VideoCard
import tv.telvy.core.ui.component.LocalNavigationFocus
import tv.telvy.core.ui.component.videoCardMenu
import tv.telvy.core.ui.contentGroupGap
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.TrendingCategory

/**
 * Home (features-public §3.4, §3.9; home-personalized §3.4, §3.5; continue-watching §3.5). While the account state
 * loads: TelvyLoading. Signed in: chips above the account's rows (mixed video/channel/playlist cards). Guest, or a
 * signed-in user whose feed fell back: one [ContentRow] per visible trending category, below a notice with one action
 * when it fell back. In every mode the Continue watching row, when it has items, is the first row (below the chips or
 * the notice); a long press on one of its cards opens the item menu (Remove from watch history, then a confirmation).
 * A row requests its first page when it is composed and further pages near its end.
 *
 * Initial focus (TV/Desktop, once): the first card of the first row, waiting at most [RowSettleWait] for the Continue
 * watching row to settle; returning from another route restores the last focused element instead.
 *
 * Edge to edge (designsystem-v2 §3.5a): the row list fills the content area up to the screen edge; the safe area
 * (`safeContentPadding`, TV overscan) is its contentPadding and the rows' start/end inset, and pads the chips and the
 * other non-scrolling content. On TV the list pins the focused row (header included) at its top padding.
 */
@Suppress("LongParameterList", "LongMethod", "ModifierParameter") // `modifier` stays last (continue-watching §3.8).
@Composable
public fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenVideo: (VideoId) -> Unit,
    onOpenChannel: (ChannelId) -> Unit,
    onOpenPlaylist: (PlaylistId) -> Unit,
    onSignIn: () -> Unit,
    modifier: Modifier = Modifier,
    /** remote-sender §3.8: extra video card menu entries (Play on TV, Add to TV queue); phones only. */
    videoMenuActions: (Video) -> List<ItemMenuAction> = NoVideoMenuActions,
): Unit = CompositionLocalProvider(LocalVideoMenuActions provides videoMenuActions) {
    val state by viewModel.state.collectAsState()
    val personal = state.personal
    val info = LocalAdaptiveInfo.current
    val phone = info.deviceType == DeviceType.Phone
    // Initial focus runs once per Home entry stack (saved): never again once anything on Home was focused.
    var initialFocusDone by rememberSaveable { mutableStateOf(phone) }
    val ui = rememberSaveable(saver = CardMenuUi.Saver) { CardMenuUi() }
    val focus = remember { HomeFocus() }
    focus.phone = phone
    val row = state.continueWatching
    val settleWaitOver = rememberSettleWait(focus)
    val initialPending = initialFocusPending(initialFocusDone) { initialFocusDone = true }
    val ctx = RowContext(
        row = row,
        viewModel = viewModel,
        ui = ui,
        focus = focus,
        guest = personal == null && state.notice == null,
        cwInitial = initialPending && row != null,
        feedInitial = initialPending && row == null && (state.continueWatchingSettled || settleWaitOver),
        onOpenVideo = onOpenVideo,
    )
    // Remembered: a new holder per composition would re-create every card's click lambda (tv-performance AC-32).
    val callbacks = remember(onOpenVideo, onOpenChannel, onOpenPlaylist) {
        Callbacks(onOpenVideo, onOpenChannel, onOpenPlaylist)
    }
    ContinueWatchingFocusEffects(ctx, state)
    Box(modifier.fillMaxSize().testTag(HomeTags.ROOT)) {
        Box(
            Modifier.fillMaxSize()
                .onFocusChanged { if (it.hasFocus) initialFocusDone = true }
                // Entry from the navigation: the last focused card, else the first card of the first row.
                // Programmatic requests (restore, initial focus) enter with FocusDirection.Enter and pass through.
                .focusProperties {
                    onEnter = {
                        if (!phone && requestedFocusDirection != FocusDirection.Enter) focus.enter(row)
                    }
                }
                .focusRequester(focus.content)
                .focusGroup(),
        ) {
            when {
                state.accountLoading -> TelvyLoading(Modifier.padding(safeContentPadding).testTag(HomeTags.LOADING))
                personal != null ->
                    PersonalContent(personal, viewModel, callbacks, ctx)
                else -> PublicContent(state, viewModel, onOpenVideo, onSignIn, ctx)
            }
        }
        HomeOverlays(ctx, state, onOpenChannel)
    }
}

/**
 * Whether Home's initial focus is still to run. navigation-restyle §3.8: the user's move wins; once focus is in the
 * TV drawer ([LocalNavigationFocus]), the initial focus is skipped ([onSkipped] marks it done). The local is read only
 * while the initial focus is pending, so later drawer focus changes never recompose Home.
 */
@Composable
private fun initialFocusPending(done: Boolean, onSkipped: () -> Unit): Boolean {
    if (done) return false
    val skip = LocalNavigationFocus.current.value
    if (skip) SideEffect(onSkipped)
    return !skip
}

private class Callbacks(
    val onOpenVideo: (VideoId) -> Unit,
    val onOpenChannel: (ChannelId) -> Unit,
    val onOpenPlaylist: (PlaylistId) -> Unit,
)

/** Feed card modifier: initial focus, the first-card requester (Down from the Continue watching row), entry target. */
@Composable
private fun Modifier.homeCard(ctx: RowContext, first: Boolean): Modifier {
    val focus = ctx.focus
    if (first) {
        DisposableEffect(focus) {
            focus.firstFeedAttached = true
            onDispose { focus.firstFeedAttached = false }
        }
    }
    val own = remember { FocusRequester() }
    return this
        .focusRequester(own)
        .then(if (first && ctx.feedInitial) Modifier.initialFocus(focus.initialFeed) else Modifier)
        .then(if (first) Modifier.focusRequester(focus.firstFeedCard) else Modifier)
        .onFocusChanged { if (it.isFocused) focus.entryTarget = own }
}

@Composable
private fun PublicContent(
    state: HomeUiState,
    viewModel: HomeViewModel,
    onOpenVideo: (VideoId) -> Unit,
    onSignIn: () -> Unit,
    ctx: RowContext,
) {
    val notice = state.notice
    if (state.sections.isEmpty() && notice == null && ctx.row == null) {
        EmptyState(
            text = stringResource(Res.string.home_empty),
            modifier = Modifier.padding(safeContentPadding).testTag(HomeTags.EMPTY),
            actionLabel = stringResource(Res.string.action_refresh),
            onAction = viewModel::refresh,
        )
        return
    }
    val firstCategory = state.sections.firstOrNull()?.category
    val listState = rememberLazyListState()
    HomeListEffects(ctx, listState)
    val safe = safeContentPadding
    HomeList(listState, PaddingValues(top = safe.calculateTopPadding(), bottom = safe.calculateBottomPadding())) {
        if (notice != null) {
            item(key = NoticeKey, contentType = NoticeKey) {
                Notice(notice, onSignIn = onSignIn, onRetry = viewModel::retryPersonal)
            }
        }
        continueWatchingItem(ctx)
        items(state.sections, key = { it.category.name }, contentType = { RowContentType }) { section ->
            val category = section.category
            val firstRow = category == firstCategory
            ContentRow(
                title = stringResource(category.title),
                state = section.items,
                key = { it.id },
                onLoadMore = { viewModel.loadMore(category) },
                onRetry = { viewModel.retry(category) },
                modifier = Modifier.testTag(HomeTags.row(category)),
            ) { video ->
                val index = section.items.items.indexOfFirst { it === video }
                VideoCard(
                    video = video,
                    onClick = { onOpenVideo(video.id) },
                    modifier = Modifier.testTag(HomeTags.card(video.id))
                        .homeCard(ctx, first = firstRow && index == 0)
                        .videoCardMenu(ctx.ui.menu, viewModel, category.name, video, index),
                )
            }
        }
        // Reloads every row and re-checks hidden (empty or broken) categories (AC-14a).
        refreshItem(viewModel, ctx.focus)
    }
}

/** Fallback banner (home-personalized §3.5): the reason and one action, Sign in or Retry. */
@Composable
private fun Notice(notice: HomeNotice, onSignIn: () -> Unit, onRetry: () -> Unit) {
    val text = when (notice) {
        HomeNotice.SignInAgain -> Res.string.home_notice_sign_in_again
        HomeNotice.PersonalUnavailable -> Res.string.home_notice_unavailable
        HomeNotice.PersonalEmpty -> Res.string.home_notice_empty
    }
    val signIn = notice == HomeNotice.SignInAgain
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .safeHorizontalPadding()
            .testTag(HomeTags.NOTICE)
            .padding(vertical = TelvyTheme.spacing.s)
            .dpadFocusGroup(restoreFocus = false),
        horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TelvyText(stringResource(text), style = TelvyTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        TelvyButton(
            onClick = if (signIn) onSignIn else onRetry,
            modifier = Modifier.testTag(HomeTags.NOTICE_ACTION),
        ) {
            TelvyText(stringResource(if (signIn) Res.string.library_sign_in else Res.string.action_retry))
        }
    }
}

@Composable
private fun PersonalContent(
    personal: PersonalHome,
    viewModel: HomeViewModel,
    callbacks: Callbacks,
    ctx: RowContext,
) {
    val safe = safeContentPadding
    Column(
        modifier = Modifier.fillMaxSize().testTag(HomeTags.PERSONAL),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
    ) {
        // Drawn above the rows on an opaque backing: rows scroll under the chips, never over them.
        Chips(
            personal,
            onSelect = viewModel::selectChip,
            Modifier.scrollerChrome().padding(top = safe.calculateTopPadding()),
        )
        Box(Modifier.fillMaxSize().testTag(HomeTags.CONTENT)) {
            when {
                // The Continue watching row keeps its list item (and focus) while the feed loads or fails.
                personal.rows.isNotEmpty() || ctx.row != null -> Rows(personal, viewModel, callbacks, ctx)
                else -> RowsPlaceholder(
                    personal,
                    viewModel,
                    Modifier.safeHorizontalPadding().padding(bottom = safe.calculateBottomPadding()),
                )
            }
        }
    }
}

/** The personal feed without rows: loading, its error (Retry) or empty (Refresh). */
@Composable
private fun RowsPlaceholder(personal: PersonalHome, viewModel: HomeViewModel, modifier: Modifier) {
    val error = personal.rowsError
    when {
        personal.rowsLoading -> TelvyLoading(modifier.testTag(HomeTags.LOADING))
        error != null -> ErrorState(error, onRetry = viewModel::retryRows, modifier = modifier.testTag(HomeTags.ERROR))
        else -> EmptyState(
            text = stringResource(Res.string.home_empty),
            modifier = modifier.testTag(HomeTags.EMPTY),
            actionLabel = stringResource(Res.string.action_refresh),
            onAction = viewModel::refresh,
        )
    }
}

/** Selection on Enter/click only (library §7 decision 9); scrollable on compact phones. */
@Composable
private fun Chips(personal: PersonalHome, onSelect: (HomeChipUi) -> Unit, modifier: Modifier) {
    val scrollable = LocalAdaptiveInfo.current.windowSizeClass.width == WindowWidthSizeClass.Compact
    Row(
        modifier = modifier
            .fillMaxWidth()
            .safeHorizontalPadding()
            .testTag(HomeTags.CHIPS)
            .then(if (scrollable) Modifier.chipScroll() else Modifier)
            .dpadFocusGroup(restoreFocus = true),
        horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        personal.chips.forEachIndexed { index, chip ->
            TelvyChip(
                label = chip.label(),
                selected = chip == personal.selected,
                onClick = { onSelect(chip) },
                modifier = Modifier.testTag(HomeTags.chip(index)),
            )
        }
    }
}

@Composable
private fun Rows(personal: PersonalHome, viewModel: HomeViewModel, callbacks: Callbacks, ctx: RowContext) {
    val listState = rememberLazyListState()
    HomeListEffects(ctx, listState)
    val current by rememberUpdatedState(personal)
    // Vertical paging: the last 2 rows becoming visible loads the next page (one load at a time).
    LaunchedEffect(listState) {
        snapshotFlow {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            val page = current
            last >= page.rows.size - VerticalLoadThreshold &&
                !page.rowsLoading && page.rowsError == null && !page.endReached
        }.distinctUntilChanged().filter { it }.collect { viewModel.loadMoreRows() }
    }
    val firstKey = personal.rows.firstOrNull()?.key
    // Below the chips: no top safe-area inset (the chips took it).
    HomeList(listState, PaddingValues(bottom = safeContentPadding.calculateBottomPadding())) {
        continueWatchingItem(ctx)
        items(personal.rows, key = { it.key }, contentType = { RowContentType }) { row ->
            ContentRow(
                title = row.title ?: stringResource(Res.string.home_personal_recommended),
                state = row.items,
                key = { it.item.key() },
                onLoadMore = { viewModel.loadMoreInRow(row.key) },
                onRetry = { viewModel.retryRow(row.key) },
                modifier = Modifier.testTag(HomeTags.personalRow(row.key)),
            ) { entry ->
                val index = row.items.items.indexOfFirst { it === entry }
                Entry(entry, callbacks, Modifier.homeCard(ctx, row.key == firstKey && index == 0)) { video ->
                    Modifier.videoCardMenu(ctx.ui.menu, viewModel, row.key, video, index)
                }
            }
        }
        if (personal.rows.isEmpty()) {
            item(key = PagingKey, contentType = PagingKey) {
                RowsPlaceholder(
                    personal,
                    viewModel,
                    Modifier.fillParentMaxHeight(PlaceholderHeight).safeHorizontalPadding(),
                )
            }
            return@HomeList
        }
        val error = personal.rowsError
        when {
            personal.rowsLoading -> item(key = PagingKey, contentType = PagingKey) {
                TelvyText(stringResource(Res.string.state_loading), Modifier.safeHorizontalPadding())
            }
            error != null -> item(key = PagingKey, contentType = PagingKey) {
                ErrorState(
                    error,
                    onRetry = viewModel::retryRows,
                    modifier = Modifier.safeHorizontalPadding().testTag(HomeTags.ERROR),
                )
            }
        }
        refreshItem(viewModel, ctx.focus)
    }
}

/** One personal entry; only video cards get the item menu ([menu], video-card-menu §1). */
@Composable
private fun Entry(
    entry: FeedEntry,
    callbacks: Callbacks,
    modifier: Modifier,
    menu: @Composable (Video) -> Modifier,
) {
    when (val item = entry.item) {
        is ContentItem.VideoItem -> VideoCard(
            video = item.video,
            onClick = { callbacks.onOpenVideo(item.video.id) },
            progress = entry.progress?.fraction,
            modifier = modifier.testTag(HomeTags.card(item.video.id)).then(menu(item.video)),
        )
        is ContentItem.ChannelItem -> ChannelCard(
            item.channel,
            onClick = { callbacks.onOpenChannel(item.channel.id) },
            modifier = modifier.testTag(HomeTags.channelCard(item.channel.id)),
        )
        is ContentItem.PlaylistItem -> PlaylistCard(
            item.playlist,
            onClick = { callbacks.onOpenPlaylist(item.playlist.id) },
            modifier = modifier.testTag(HomeTags.playlistCard(item.playlist.id)),
        )
    }
}

private fun LazyListScope.refreshItem(viewModel: HomeViewModel, focus: HomeFocus) {
    item(key = RefreshKey, contentType = RefreshKey) {
        Box(Modifier.fillMaxWidth().safeHorizontalPadding(), contentAlignment = Alignment.Center) {
            TelvyButton(
                onClick = viewModel::refresh,
                style = TelvyButtonStyle.Secondary,
                modifier = Modifier.testTag(HomeTags.REFRESH).focusRequester(focus.refresh),
            ) {
                TelvyText(stringResource(Res.string.action_refresh))
            }
        }
    }
}

@Composable
internal fun HomeChipUi.label(): String = when (this) {
    HomeChipUi.ForYou -> stringResource(Res.string.home_chip_for_you)
    is HomeChipUi.Server -> chip.title
    is HomeChipUi.Topic -> stringResource(topic.title)
}

private const val RefreshKey = "tv.telvy.feature.home:refresh"
private const val NoticeKey = "tv.telvy.feature.home:notice"
private const val PagingKey = "tv.telvy.feature.home:paging"

/** Content type of every feed row, so rows (and not the notice, paging or Refresh items) share one reuse pool. */
private const val RowContentType = "tv.telvy.feature.home:row"
private const val VerticalLoadThreshold = 2
private const val PlaceholderHeight = 0.5f

internal val TrendingCategory.title: StringResource
    get() = when (this) {
        TrendingCategory.Live -> Res.string.home_category_live
        TrendingCategory.Music -> Res.string.home_category_music
        TrendingCategory.Gaming -> Res.string.home_category_gaming
        TrendingCategory.MoviesAndTrailers -> Res.string.home_category_movies_and_trailers
        TrendingCategory.Podcasts -> Res.string.home_category_podcasts
    }

internal val HomeTopic.title: StringResource
    get() = when (this) {
        HomeTopic.ForYou -> Res.string.home_chip_for_you
        HomeTopic.Music -> Res.string.home_topic_music
        HomeTopic.Gaming -> Res.string.home_topic_gaming
        HomeTopic.News -> Res.string.home_topic_news
        HomeTopic.Sports -> Res.string.home_topic_sports
    }

/** Test tags of the home screen nodes. */
internal object HomeTags {
    const val ROOT = "home_root"
    const val LIST = "home_list"
    const val EMPTY = "home_empty"
    const val REFRESH = "home_refresh"
    const val LOADING = "home_loading"
    const val NOTICE = "home_notice"
    const val NOTICE_ACTION = "home_notice_action"
    const val PERSONAL = "home_personal"
    const val CHIPS = "home_chips"
    const val CONTENT = "home_content"
    const val ERROR = "home_error"
    const val CONTINUE_WATCHING = "home_continue_watching"
    const val REMOVAL_DIALOG = "home_removal_dialog"
    const val REMOVAL_CANCEL = "home_removal_cancel"
    const val REMOVAL_CONFIRM = "home_removal_confirm"
    const val REMOVAL_ERROR = "home_removal_error"

    fun row(category: TrendingCategory): String = "home_row_${category.name}"

    fun personalRow(key: String): String = "home_personal_row_$key"

    fun chip(index: Int): String = "home_chip_$index"

    fun card(id: VideoId): String = "home_card_${id.value}"

    fun continueWatchingCard(id: VideoId): String = "home_cw_card_${id.value}"

    fun channelCard(id: ChannelId): String = "home_channel_${id.value}"

    fun playlistCard(id: PlaylistId): String = "home_playlist_${id.value}"
}

/** Horizontally scrolling chips: `focusBleed` + matching padding keep the focus ring unclipped (designsystem-v2). */
@Composable
private fun Modifier.chipScroll(): Modifier =
    focusBleed(horizontal = true).horizontalScroll(rememberScrollState()).padding(horizontal = FocusBleed)

/**
 * Home's row list (designsystem-v2 §3.5a): fills the content area edge to edge with [padding] (the vertical safe area)
 * as contentPadding, the focus glow unclipped where it is smaller, rows [contentGroupGap] apart; on TV the focused row
 * is pinned at the top padding (the row relays its own bounds, header included).
 */
@Composable
private fun HomeList(state: LazyListState, padding: PaddingValues, content: LazyListScope.() -> Unit) {
    val bleed = containerFocusBleed
    val scrollerPadding = padding.withFocusBleed(bleed)
    TvPivot(
        leading = scrollerPadding.calculateTopPadding(),
        enabled = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv,
    ) {
        LazyColumn(
            state = state,
            modifier = Modifier.fillMaxSize().testTag(HomeTags.LIST)
                .focusBleed(padding, bleed)
                .dpadFocusGroup(restoreFocus = false),
            contentPadding = scrollerPadding,
            verticalArrangement = Arrangement.spacedBy(contentGroupGap()),
            content = content,
        )
    }
}

/** The start/end safe-area inset for non-scrolling Home content (rows inset themselves). */
@Composable
private fun Modifier.safeHorizontalPadding(): Modifier {
    val safe = safeContentPadding
    val direction = LocalLayoutDirection.current
    return padding(start = safe.calculateStartPadding(direction), end = safe.calculateEndPadding(direction))
}
