@file:Suppress("TooManyFunctions") // Home content, hero placement and focus helpers.

package tv.telvy.feature.home

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyChip
import tv.telvy.core.designsystem.component.TelvyLoading
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.focusBleed
import tv.telvy.core.designsystem.focus.initialFocus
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
import tv.telvy.core.ui.FocusMemory
import tv.telvy.core.ui.PlaylistCard
import tv.telvy.core.ui.VideoCard
import tv.telvy.core.ui.rememberFocusMemory
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.TrendingCategory

/**
 * Home (features-public §3.4, §3.9; home-personalized §3.4, §3.5; tv-home-hero §3.3). While the account state loads:
 * TelvyLoading. Signed in: chips above the account's rows (mixed video/channel/playlist cards). Guest, or a signed-in
 * user whose feed fell back: one [ContentRow] per visible trending category, below a notice with one action when it
 * fell back. A row requests its first page when it is composed and further pages near its end.
 *
 * On TV and on Desktop windows of at least 600 dp a hero (the featured video with Play and Details) sits above the
 * rows, on a backdrop that fills the whole Home area including [contentPadding] and follows the focused video card
 * ([backdropFollowsFocus]). Initial focus (TV/Desktop, once): the hero's Play, or the first card of the first row when
 * there is no hero; returning from another route restores the last focused element instead.
 */
// Signature fixed by the spec (tv-home-hero §3.3): `modifier` stays last, after the new optional parameters.
@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod", "ModifierParameter")
@Composable
public fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenVideo: (VideoId) -> Unit,
    onOpenChannel: (ChannelId) -> Unit,
    onOpenPlaylist: (PlaylistId) -> Unit,
    onSignIn: () -> Unit,
    /** Hero Play: open the player directly (all device types). */
    onPlay: (VideoId) -> Unit = onOpenVideo,
    /** Hero Details: open the video's details screen. */
    onOpenDetails: (VideoId) -> Unit = onOpenVideo,
    /**
     * Safe-area padding for Home's foreground (TV overscan). The hero backdrop is drawn under it; text, buttons and
     * rows are laid out inside it. Default: none (the caller already padded the screen).
     */
    contentPadding: PaddingValues = PaddingValues(),
    /** Let the backdrop follow the focused card (§3.3.3). False on low-RAM devices (§3.5). */
    backdropFollowsFocus: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val personal = state.personal
    val info = LocalAdaptiveInfo.current
    // Initial focus runs once per Home entry stack (saved): never again once anything on Home was focused.
    var initialFocusDone by rememberSaveable { mutableStateOf(info.deviceType == DeviceType.Phone) }
    val restoring = remember { initialFocusDone }
    val heroState = remember { HeroState() }
    val hasContent = when {
        state.accountLoading -> false
        personal != null -> personal.rows.isNotEmpty()
        else -> state.sections.isNotEmpty() || state.notice != null
    }
    val showHero = info.showsHero() && hasContent
    val hero = state.hero
    // Identity change, chip or refresh: the backdrop drops its focus target with the content (§3.3.3).
    LaunchedEffect(hero == null) { if (hero == null) heroState.target = null }
    val chipLabel = personal?.selected?.takeIf { it != HomeChipUi.ForYou }?.label()
    val play = remember { FocusRequester() }
    val buttons = remember { FocusRequester() }
    val entry = remember { EntryTarget() }
    BoxWithConstraints(modifier.fillMaxSize().testTag(HomeTags.ROOT)) {
        if (showHero) HeroBackdrop(hero?.video, heroState, backdropFollowsFocus, restoring)
        val ui = HeroUi(
            hero = hero,
            height = heroHeight(info.deviceType, maxHeight),
            state = heroState,
            play = play,
            buttons = buttons,
            chipLabel = chipLabel,
            onPlay = { onPlay(it.id) },
            onDetails = { onOpenDetails(it.id) },
        )
        val focus = HomeFocus(
            initialFocusDone = initialFocusDone,
            hero = if (showHero) ui else null,
            placeholder = showHero && hero == null && personal == null && state.sections.any {
                it.items.isLoading && it.items.items.isEmpty()
            },
            guest = personal == null && state.notice == null,
            backdropFollowsFocus = backdropFollowsFocus,
            entry = entry,
        )
        Box(
            Modifier.fillMaxSize()
                .padding(contentPadding)
                .onFocusChanged { if (it.hasFocus) initialFocusDone = true }
                // Entry from the navigation (§3.3.4): the last focused hero button or card, else the hero's Play.
                // Programmatic requests (restore, initial focus) enter with FocusDirection.Enter and pass through.
                .focusProperties {
                    onEnter = {
                        if (showHero && hero != null && requestedFocusDirection != FocusDirection.Enter) {
                            entry.requestFocus(fallback = play)
                        }
                    }
                }
                .focusGroup(),
        ) {
            when {
                state.accountLoading -> TelvyLoading(Modifier.testTag(HomeTags.LOADING))
                personal != null ->
                    PersonalContent(personal, viewModel, Callbacks(onOpenVideo, onOpenChannel, onOpenPlaylist), focus)
                else -> PublicContent(state, viewModel, onOpenVideo, onSignIn, focus)
            }
        }
    }
}

private class Callbacks(
    val onOpenVideo: (VideoId) -> Unit,
    val onOpenChannel: (ChannelId) -> Unit,
    val onOpenPlaylist: (PlaylistId) -> Unit,
)

/** Focus and hero placement of one Home composition (tv-home-hero §3.3.2, §3.3.4). */
private class HomeFocus(
    val initialFocusDone: Boolean,
    /** Non-null when the hero is shown (TV/Desktop ≥ 600 dp with content). */
    val hero: HeroUi?,
    /** The deciding row's first page loads: the hero slot shows its placeholder. */
    val placeholder: Boolean,
    /** No chips and no notice above the hero: Up from the hero buttons goes nowhere. */
    val guest: Boolean,
    val backdropFollowsFocus: Boolean,
    val entry: EntryTarget,
) {
    val firstCard = FirstCard()
    private val featured: HeroItem? get() = hero?.hero

    /** Play takes the initial focus once the featured video is there. */
    val playInitial: Boolean get() = !initialFocusDone && featured != null

    /** The old rule: the first card of the first row, when the hero is not shown or has no video. */
    val cardInitial: Boolean get() = !initialFocusDone && (hero == null || featured == null && !placeholder)

    /** Cards of the first row go Up to the hero buttons (the one focused last). */
    val heroAboveRows: Boolean get() = featured != null

    fun onCardFocused(target: BackdropTarget?) {
        if (backdropFollowsFocus && target != null) hero?.state?.target = target
    }
}

/** Element that a D-pad entry into Home restores: the last focused hero button group or card (§3.3.4). */
private class EntryTarget {
    var target: FocusRequester? = null

    /** Requesting focus inside `onEnter` redirects the entry (and cancels the original change). */
    fun requestFocus(fallback: FocusRequester) {
        val restored = target?.let { runCatching { it.requestFocus() }.getOrDefault(false) } == true
        if (!restored) runCatching { fallback.requestFocus() }
    }
}

/** First card of the first row: Down from the hero buttons lands here (§3.3.4). */
private class FirstCard {
    val requester = FocusRequester()
    var attached = false
}

/** The hero lazy item: [HomeHero] for the featured video, its placeholder while the deciding row loads. */
private fun LazyListScope.heroItem(focus: HomeFocus, memory: FocusMemory, listState: LazyListState, index: Int) {
    val ui = focus.hero ?: return
    val hero = ui.hero
    if (hero == null && !focus.placeholder) return
    item(key = HeroKey) {
        val scope = rememberCoroutineScope()
        val positioned = Modifier.onGloballyPositioned {
            val atRest = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
            ui.state.onHeroPositioned(it, atRest)
        }
        if (hero == null) {
            HeroPlaceholder(ui.height, positioned)
        } else {
            val playInitial = remember { FocusRequester() }
            if (focus.playInitial) {
                // Rows laid out before the hero arrived keep their scroll anchor, which would leave the hero (inserted
                // above them) partly scrolled away; the first featured video starts with Home at its top.
                LaunchedEffect(Unit) { listState.scrollToItem(0) }
            }
            HomeHero(
                ui = ui,
                hero = hero,
                memory = memory,
                initialFocus = if (focus.playInitial) playInitial else null,
                buttonsFocus = {
                    if (focus.guest) up = FocusRequester.Cancel
                    if (focus.firstCard.attached) down = focus.firstCard.requester
                },
                onButtonsFocused = {
                    focus.entry.target = ui.buttons
                    // Up from the first row (or a TV pivot bring-into-view of the button, Android TV's default
                    // BringIntoViewSpec): once that scroll ends, the whole hero comes back into view (offset 0).
                    scope.launch {
                        withFrameNanos { }
                        snapshotFlow { listState.isScrollInProgress }.first { !it }
                        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == HeroKey }
                        if (info == null || info.offset < 0) listState.animateScrollToItem(index)
                    }
                },
                modifier = positioned,
            )
        }
    }
}

/** Keeps [HeroState.dimmed] in sync with the list: the hero scrolled (top offset < 0) or not visible. */
@Composable
private fun DimEffect(focus: HomeFocus, listState: LazyListState) {
    val state = focus.hero?.state ?: return
    LaunchedEffect(listState, state) {
        snapshotFlow {
            val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == HeroKey }
            info == null || info.offset < 0
        }.collect { state.dimmed = it }
    }
}

/** Card modifier: initial focus, the first-card requester, Up to the hero for the first row, backdrop target. */
@Composable
private fun Modifier.homeCard(
    focus: HomeFocus,
    firstRow: Boolean,
    first: Boolean,
    target: () -> BackdropTarget?,
    initial: FocusRequester,
): Modifier {
    if (first) {
        DisposableEffect(focus.firstCard) {
            focus.firstCard.attached = true
            onDispose { focus.firstCard.attached = false }
        }
    }
    val hero = focus.hero
    val own = remember { FocusRequester() }
    return this
        .focusRequester(own)
        .then(if (first && focus.cardInitial) Modifier.initialFocus(initial) else Modifier)
        .then(if (first) Modifier.focusRequester(focus.firstCard.requester) else Modifier)
        .then(
            if (firstRow && focus.heroAboveRows && hero != null) {
                // Not composed (scrolled away): the list's beyond-bounds search composes it and enters the group.
                Modifier.focusProperties { if (hero.buttonsAttached) up = hero.buttons }
            } else {
                Modifier
            },
        )
        .onFocusChanged {
            if (it.isFocused) {
                focus.entry.target = own
                focus.onCardFocused(target())
            }
        }
}

/** Row neighbours of item [index] that are videos (prefetched with the backdrop, §3.3.3). */
private fun <T> neighbours(items: List<T>, index: Int, video: (T) -> Video?): List<Video> =
    listOfNotNull(items.getOrNull(index - 1)?.let(video), items.getOrNull(index + 1)?.let(video))

@Composable
private fun PublicContent(
    state: HomeUiState,
    viewModel: HomeViewModel,
    onOpenVideo: (VideoId) -> Unit,
    onSignIn: () -> Unit,
    focus: HomeFocus,
) {
    val notice = state.notice
    if (state.sections.isEmpty() && notice == null) {
        EmptyState(
            text = stringResource(Res.string.home_empty),
            modifier = Modifier.testTag(HomeTags.EMPTY),
            actionLabel = stringResource(Res.string.action_refresh),
            onAction = viewModel::refresh,
        )
        return
    }
    val firstCard = remember { FocusRequester() }
    val firstCategory = state.sections.firstOrNull()?.category
    val listState = rememberLazyListState()
    val memory = rememberFocusMemory()
    DimEffect(focus, listState)
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag(HomeTags.LIST).focusBleed(vertical = true)
            .dpadFocusGroup(restoreFocus = false),
        contentPadding = PaddingValues(vertical = FocusBleed),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
    ) {
        if (notice != null) {
            item(key = NoticeKey) {
                Notice(notice, onSignIn = onSignIn, onRetry = viewModel::retryPersonal)
            }
        }
        heroItem(focus, memory, listState, index = if (notice != null) 1 else 0)
        items(state.sections, key = { it.category.name }) { section ->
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
                val items = section.items.items
                VideoCard(
                    video = video,
                    onClick = { onOpenVideo(video.id) },
                    modifier = Modifier.testTag(HomeTags.card(video.id)).homeCard(
                        focus = focus,
                        firstRow = firstRow,
                        first = firstRow && video == items.first(),
                        target = { BackdropTarget(video, neighbours(items, items.indexOf(video)) { it }) },
                        initial = firstCard,
                    ),
                )
            }
        }
        // Reloads every row and re-checks hidden (empty or broken) categories (AC-14a).
        refreshItem(viewModel)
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
    focus: HomeFocus,
) {
    Column(
        modifier = Modifier.fillMaxSize().testTag(HomeTags.PERSONAL),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
    ) {
        Chips(personal, onSelect = viewModel::selectChip)
        val error = personal.rowsError
        Box(Modifier.fillMaxSize().testTag(HomeTags.CONTENT)) {
            when {
                personal.rows.isNotEmpty() -> Rows(personal, viewModel, callbacks, focus)
                personal.rowsLoading -> TelvyLoading(Modifier.testTag(HomeTags.LOADING))
                error != null ->
                    ErrorState(error, onRetry = viewModel::retryRows, modifier = Modifier.testTag(HomeTags.ERROR))
                else -> EmptyState(
                    text = stringResource(Res.string.home_empty),
                    modifier = Modifier.testTag(HomeTags.EMPTY),
                    actionLabel = stringResource(Res.string.action_refresh),
                    onAction = viewModel::refresh,
                )
            }
        }
    }
}

/** Selection on Enter/click only (library §7 decision 9); scrollable on compact phones. */
@Composable
private fun Chips(personal: PersonalHome, onSelect: (HomeChipUi) -> Unit) {
    val scrollable = LocalAdaptiveInfo.current.windowSizeClass.width == WindowWidthSizeClass.Compact
    Row(
        modifier = Modifier
            .fillMaxWidth()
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

@Suppress("LongMethod")
@Composable
private fun Rows(personal: PersonalHome, viewModel: HomeViewModel, callbacks: Callbacks, focus: HomeFocus) {
    val firstCard = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val memory = rememberFocusMemory()
    DimEffect(focus, listState)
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
    val firstKey = personal.rows.first().key
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag(HomeTags.LIST).focusBleed(vertical = true)
            .dpadFocusGroup(restoreFocus = false),
        contentPadding = PaddingValues(vertical = FocusBleed),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
    ) {
        heroItem(focus, memory, listState, index = 0)
        items(personal.rows, key = { it.key }) { row ->
            ContentRow(
                title = row.title ?: stringResource(Res.string.home_personal_recommended),
                state = row.items,
                key = { it.item.key() },
                onLoadMore = { viewModel.loadMoreInRow(row.key) },
                onRetry = { viewModel.retryRow(row.key) },
                modifier = Modifier.testTag(HomeTags.personalRow(row.key)),
            ) { entry ->
                val firstRow = row.key == firstKey
                val entries = row.items.items
                val video = (entry.item as? ContentItem.VideoItem)?.video
                Entry(
                    entry,
                    callbacks,
                    Modifier.homeCard(
                        focus = focus,
                        firstRow = firstRow,
                        first = firstRow && entry == entries.first(),
                        target = {
                            video?.let { v ->
                                BackdropTarget(v, neighbours(entries, entries.indexOf(entry)) { it.item.videoOrNull() })
                            }
                        },
                        initial = firstCard,
                    ),
                )
            }
        }
        val error = personal.rowsError
        when {
            personal.rowsLoading -> item(key = PagingKey) { TelvyText(stringResource(Res.string.state_loading)) }
            error != null -> item(key = PagingKey) {
                ErrorState(error, onRetry = viewModel::retryRows, modifier = Modifier.testTag(HomeTags.ERROR))
            }
        }
        refreshItem(viewModel)
    }
}

@Composable
private fun Entry(entry: FeedEntry, callbacks: Callbacks, modifier: Modifier) {
    when (val item = entry.item) {
        is ContentItem.VideoItem -> VideoCard(
            video = item.video,
            onClick = { callbacks.onOpenVideo(item.video.id) },
            progress = entry.progress?.fraction,
            modifier = modifier.testTag(HomeTags.card(item.video.id)),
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

private fun ContentItem.videoOrNull(): Video? = (this as? ContentItem.VideoItem)?.video

private fun LazyListScope.refreshItem(viewModel: HomeViewModel) {
    item(key = RefreshKey) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            TelvyButton(
                onClick = viewModel::refresh,
                style = TelvyButtonStyle.Secondary,
                modifier = Modifier.testTag(HomeTags.REFRESH),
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
private const val VerticalLoadThreshold = 2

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
    const val HERO = "home_hero"
    const val HERO_TITLE = "home_hero_title"
    const val HERO_PLAY = "home_hero_play"
    const val HERO_DETAILS = "home_hero_details"
    const val HERO_PROGRESS = "home_hero_progress"
    const val HERO_PLACEHOLDER = "home_hero_placeholder"

    fun row(category: TrendingCategory): String = "home_row_${category.name}"

    fun personalRow(key: String): String = "home_personal_row_$key"

    fun chip(index: Int): String = "home_chip_$index"

    fun card(id: VideoId): String = "home_card_${id.value}"

    fun channelCard(id: ChannelId): String = "home_channel_${id.value}"

    fun playlistCard(id: PlaylistId): String = "home_playlist_${id.value}"
}

/** Horizontally scrolling chips: `focusBleed` + matching padding keep the focus ring unclipped (designsystem-v2). */
@Composable
private fun Modifier.chipScroll(): Modifier =
    focusBleed(horizontal = true).horizontalScroll(rememberScrollState()).padding(horizontal = FocusBleed)
