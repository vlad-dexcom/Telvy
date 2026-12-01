package tv.telvy.feature.home

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyChip
import tv.telvy.core.designsystem.component.TelvyLoading
import tv.telvy.core.designsystem.component.TelvyMessage
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.focusBleed
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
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
import tv.telvy.core.ui.ErrorState
import tv.telvy.core.ui.PlaylistCard
import tv.telvy.core.ui.VideoCard
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.TrendingCategory

/**
 * Home (features-public §3.4, §3.9; home-personalized §3.4, §3.5). While the account state loads: TelvyLoading.
 * Signed in: chips above the account's rows (mixed video/channel/playlist cards). Guest, or a signed-in user whose
 * feed fell back: one [ContentRow] per visible trending category, below a notice with one action when it fell back.
 * A row requests its first page when it is composed and further pages near its end. On TV and Desktop the first card
 * of the first row takes focus once; returning from another route restores the row's own focus instead. TV overscan
 * comes from the app's content padding.
 */
@Suppress("LongParameterList") // Signature fixed by the spec (home-personalized §3.4).
@Composable
public fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenVideo: (VideoId) -> Unit,
    onOpenChannel: (ChannelId) -> Unit,
    onOpenPlaylist: (PlaylistId) -> Unit,
    onSignIn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val personal = state.personal
    when {
        state.accountLoading -> TelvyLoading(modifier.testTag(HomeTags.LOADING))
        personal != null ->
            PersonalContent(personal, viewModel, Callbacks(onOpenVideo, onOpenChannel, onOpenPlaylist), modifier)
        else -> PublicContent(state, viewModel, onOpenVideo, onSignIn, modifier)
    }
}

private class Callbacks(
    val onOpenVideo: (VideoId) -> Unit,
    val onOpenChannel: (ChannelId) -> Unit,
    val onOpenPlaylist: (PlaylistId) -> Unit,
)

@Composable
private fun PublicContent(
    state: HomeUiState,
    viewModel: HomeViewModel,
    onOpenVideo: (VideoId) -> Unit,
    onSignIn: () -> Unit,
    modifier: Modifier,
) {
    val notice = state.notice
    if (state.sections.isEmpty() && notice == null) {
        TelvyMessage(
            text = stringResource(Res.string.home_empty),
            modifier = modifier.testTag(HomeTags.EMPTY),
            actionLabel = stringResource(Res.string.action_refresh),
            onAction = viewModel::refresh,
        )
        return
    }
    val focusFirstCard = LocalAdaptiveInfo.current.deviceType != DeviceType.Phone
    var initialFocusDone by rememberSaveable { mutableStateOf(!focusFirstCard) }
    val firstCard = remember { FocusRequester() }
    val firstCategory = state.sections.firstOrNull()?.category
    LazyColumn(
        modifier = modifier.fillMaxSize().testTag(HomeTags.LIST).focusBleed(vertical = true)
            .dpadFocusGroup(restoreFocus = false),
        contentPadding = PaddingValues(vertical = FocusBleed),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
    ) {
        if (notice != null) {
            item(key = NoticeKey) {
                Notice(notice, onSignIn = onSignIn, onRetry = viewModel::retryPersonal)
            }
        }
        items(state.sections, key = { it.category.name }) { section ->
            val category = section.category
            ContentRow(
                title = stringResource(category.title),
                state = section.items,
                key = { it.id },
                onLoadMore = { viewModel.loadMore(category) },
                onRetry = { viewModel.retry(category) },
                modifier = Modifier.testTag(HomeTags.row(category)),
            ) { video ->
                val first = !initialFocusDone && category == firstCategory && video == section.items.items.first()
                VideoCard(
                    video = video,
                    onClick = { onOpenVideo(video.id) },
                    modifier = Modifier.testTag(HomeTags.card(video.id))
                        .then(if (first) Modifier.initialFocus(firstCard) else Modifier)
                        .onFocusChanged { if (it.isFocused) initialFocusDone = true },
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
    modifier: Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize().testTag(HomeTags.PERSONAL),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
    ) {
        Chips(personal, onSelect = viewModel::selectChip)
        val error = personal.rowsError
        Box(Modifier.fillMaxSize().testTag(HomeTags.CONTENT)) {
            when {
                personal.rows.isNotEmpty() -> Rows(personal, viewModel, callbacks)
                personal.rowsLoading -> TelvyLoading(Modifier.testTag(HomeTags.LOADING))
                error != null ->
                    ErrorState(error, onRetry = viewModel::retryRows, modifier = Modifier.testTag(HomeTags.ERROR))
                else -> TelvyMessage(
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

@Composable
private fun Rows(personal: PersonalHome, viewModel: HomeViewModel, callbacks: Callbacks) {
    val focusFirstCard = LocalAdaptiveInfo.current.deviceType != DeviceType.Phone
    var initialFocusDone by rememberSaveable { mutableStateOf(!focusFirstCard) }
    val firstCard = remember { FocusRequester() }
    val listState = rememberLazyListState()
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
        items(personal.rows, key = { it.key }) { row ->
            ContentRow(
                title = row.title ?: stringResource(Res.string.home_personal_recommended),
                state = row.items,
                key = { it.item.key() },
                onLoadMore = { viewModel.loadMoreInRow(row.key) },
                onRetry = { viewModel.retryRow(row.key) },
                modifier = Modifier.testTag(HomeTags.personalRow(row.key)),
            ) { entry ->
                val first = !initialFocusDone && row.key == firstKey && entry == row.items.items.first()
                Entry(
                    entry,
                    callbacks,
                    Modifier.then(if (first) Modifier.initialFocus(firstCard) else Modifier)
                        .onFocusChanged { if (it.isFocused) initialFocusDone = true },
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
private fun HomeChipUi.label(): String = when (this) {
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
