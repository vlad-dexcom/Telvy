package tv.telvy.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass
import tv.telvy.core.designsystem.adaptive.safeContentPadding
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyChip
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.focusHighlight
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.focus.scrollerChrome
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.search_did_you_mean
import tv.telvy.core.resources.search_field_description
import tv.telvy.core.resources.search_field_hint
import tv.telvy.core.resources.search_filter_all
import tv.telvy.core.resources.search_filter_channels
import tv.telvy.core.resources.search_filter_playlists
import tv.telvy.core.resources.search_filter_videos
import tv.telvy.core.resources.search_no_results
import tv.telvy.core.resources.search_showing_results_for
import tv.telvy.core.ui.CardKind
import tv.telvy.core.ui.ChannelCard
import tv.telvy.core.ui.ContentGrid
import tv.telvy.core.ui.EmptyState
import tv.telvy.core.ui.PlaylistCard
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.VideoCard
import tv.telvy.core.ui.component.CardMenu
import tv.telvy.core.ui.component.ChannelMenuHost
import tv.telvy.core.ui.component.ItemMenuAction
import tv.telvy.core.ui.component.LocalVideoMenuActions
import tv.telvy.core.ui.component.NoVideoMenuActions
import tv.telvy.core.ui.component.TelvyNotice
import tv.telvy.core.ui.component.TelvyTone
import tv.telvy.core.ui.component.VideoCardMenuOverlay
import tv.telvy.core.ui.component.videoCardMenu
import tv.telvy.core.ui.paneGap
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.SearchFilter

/** TV: 280dp leaves 472dp for the results, two 216dp columns (screens-restyle §3.6, §3.1a). */
private val EntriesWidth = 280.dp
private val FieldHeight = 48.dp
private val FieldHeightTv = 56.dp

/**
 * Search (features-public §3.5, §3.9). Field on top; suggestions/history on the left and filters + results on the
 * right, except on compact phones where the suggestion/history list is replaced by the results after submit. On TV
 * and Desktop the field has initial focus while there are no results. Down goes field → suggestions/history →
 * filter chips → results.
 *
 * Voice (voice-search §3.2): a mic button at the end of the field row (Right from the field on TV) while voice input
 * is available, and an inline panel below the field while listening or showing the rationale, the blocked state or a
 * failure. Back on the panel cancels/dismisses it first. Requests posted to [SearchRequests] are handled while the
 * screen is shown; leaving it cancels a running voice session.
 */
@Suppress("LongParameterList") // features-public §3.5 signature plus the remote-sender §3.8 menu slot.
@Composable
public fun SearchScreen(
    viewModel: SearchViewModel,
    onOpenVideo: (VideoId) -> Unit,
    onOpenChannel: (ChannelId) -> Unit,
    onOpenPlaylist: (PlaylistId) -> Unit,
    modifier: Modifier = Modifier,
    /** remote-sender §3.8: extra video card menu entries (Play on TV, Add to TV queue); phones only. */
    videoMenuActions: (Video) -> List<ItemMenuAction> = NoVideoMenuActions,
): Unit = CompositionLocalProvider(LocalVideoMenuActions provides videoMenuActions) {
    val state by viewModel.state.collectAsState()
    val info = LocalAdaptiveInfo.current
    val compact = info.windowSizeClass.width == WindowWidthSizeClass.Compact
    val focus = remember { SearchFocus() }
    val callbacks = ResultCallbacks(onOpenVideo, onOpenChannel, onOpenPlaylist)
    VoiceEffects(viewModel, state.voice, info.deviceType, focus.mic)
    val menu = rememberSaveable(saver = CardMenu.Saver) { CardMenu() }
    val container = resultsContainer(state)
    Box(modifier.fillMaxSize()) {
        SearchContent(state, viewModel, focus, ResultMenu(menu, viewModel, container), callbacks, compact)
        val open = menu.open
        val video = if (open?.container == container) {
            state.results?.items?.firstNotNullOfOrNull { item ->
                (item as? ContentItem.VideoItem)?.video?.takeIf { it.id.value == open.video }
            }
        } else {
            null
        }
        VideoCardMenuOverlay(
            menu = menu,
            video = video,
            target = state.channelTarget,
            toOpen = state.channelToOpen,
            host = viewModel,
            onOpenChannel = onOpenChannel,
        )
    }
}

/** Container key of the shown results: a new query or filter is a new container (the menu closes). */
private fun resultsContainer(state: SearchUiState): String = "${state.filter.name}:g${state.generation}"

/** What a result card needs for its item menu (video-card-menu §3.3). */
@Immutable
private data class ResultMenu(val menu: CardMenu, val host: ChannelMenuHost, val container: String)

@Suppress("LongParameterList") // Private: the screen's state, callbacks and focus targets.
@Composable
private fun SearchContent(
    state: SearchUiState,
    viewModel: SearchViewModel,
    focus: SearchFocus,
    menu: ResultMenu,
    callbacks: ResultCallbacks,
    compact: Boolean,
) {
    val hasEntries = state.suggestions.isNotEmpty() || state.history.isNotEmpty()
    val showResults = state.results != null && state.query == state.submittedQuery
    // What is composed below the field decides the Down targets (a FocusRequester must be attached to be used).
    val showEntries = hasEntries && (!compact || !showResults)
    val showChips = !compact || showResults || !hasEntries
    val chipsTarget = if (showChips) focus.chips else FocusRequester.Default
    // Edge to edge (designsystem-v2 §3.5a): nothing scrolls at the start, so the start and top safe area pad the
    // screen; the lists and the results grid run to the end and bottom screen edges with the rest as contentPadding.
    val safe = safeContentPadding
    val direction = LocalLayoutDirection.current
    val end = safe.calculateEndPadding(direction)
    val bottom = safe.calculateBottomPadding()
    Column(
        Modifier.fillMaxSize().voicePanelBack(viewModel)
            .padding(start = safe.calculateStartPadding(direction), top = safe.calculateTopPadding()),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
    ) {
        SearchFieldRow(state, viewModel, if (showEntries) focus.entries else chipsTarget, focus.mic, end)
        VoicePanel(state, viewModel, Modifier.padding(end = end))
        val resultsPadding = PaddingValues(end = end, bottom = bottom)
        when {
            !compact -> Row(horizontalArrangement = Arrangement.spacedBy(paneGap())) {
                Entries(
                    state,
                    viewModel,
                    focus.entries,
                    chipsTarget,
                    Modifier.width(EntriesWidth).fillMaxHeight(),
                    bottomPadding = bottom,
                )
                Results(state, viewModel, focus, callbacks, menu, Modifier.weight(1f), resultsPadding)
            }
            showChips -> Results(state, viewModel, focus, callbacks, menu, Modifier.fillMaxSize(), resultsPadding)
            else -> Entries(
                state,
                viewModel,
                focus.entries,
                chipsTarget,
                Modifier.fillMaxSize().padding(end = end),
                bottomPadding = bottom,
            )
        }
    }
}

private class SearchFocus {
    val entries = FocusRequester()
    val chips = FocusRequester()
    val mic = FocusRequester()
}

/** The field and, while voice input is available, the mic button at the end of the row (voice-search §3.2). */
@Composable
private fun SearchFieldRow(
    state: SearchUiState,
    viewModel: SearchViewModel,
    down: FocusRequester,
    mic: FocusRequester,
    endPadding: Dp,
) {
    val deviceType = LocalAdaptiveInfo.current.deviceType
    val micShown = state.voice != VoiceUiState.Hidden
    Row(
        Modifier.fillMaxWidth().padding(end = endPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
    ) {
        SearchField(
            query = state.query,
            onQueryChange = viewModel::onQueryChange,
            onSubmit = { viewModel.submit() },
            down = down,
            right = if (micShown && deviceType == DeviceType.Tv) mic else null,
            initialFocus = deviceType != DeviceType.Phone && state.results == null,
            modifier = Modifier.weight(1f),
        )
        if (micShown) MicButton(viewModel, mic)
    }
}

private class ResultCallbacks(
    val onOpenVideo: (VideoId) -> Unit,
    val onOpenChannel: (ChannelId) -> Unit,
    val onOpenPlaylist: (PlaylistId) -> Unit,
)

@Suppress("LongParameterList") // Private: the field's state, its callbacks and its Down/Right targets.
@Composable
private fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    down: FocusRequester,
    right: FocusRequester?,
    initialFocus: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = TelvyTheme.colors
    val height = if (LocalAdaptiveInfo.current.deviceType == DeviceType.Tv) FieldHeightTv else FieldHeight
    val description = stringResource(Res.string.search_field_description)
    val hint = stringResource(Res.string.search_field_hint)
    val requester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        textStyle = TelvyTheme.typography.bodyLarge.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
        modifier = modifier
            .height(height)
            .testTag(SearchTags.FIELD)
            .semantics { contentDescription = description }
            // Remote mode: the v2 ring as well, without scaling the field (screens-restyle §3.6).
            .focusHighlight(TelvyTheme.shapes.pill, focusedScale = 1f)
            .then(if (initialFocus) Modifier.initialFocus(requester) else Modifier.focusRequester(requester))
            .onFocusChanged { focused = it.isFocused }
            // Down goes to the first suggestion/history entry, else the filter chips (§3.5), whichever is composed.
            .focusProperties {
                this.down = down
                if (right != null) this.right = right
            }
            // A single-line text field consumes Down (cursor to end) before the root dpadNavigation sees it, so the
            // field forwards it to the same moveFocus first; consumed only if focus actually moved (§3.5 exception).
            // On TV, Right goes to the mic button the same way (voice-search §3.2; the IME edits the text there).
            .onPreviewKeyEvent { event ->
                val direction = when {
                    event.key == Key.DirectionDown -> FocusDirection.Down
                    event.key == Key.DirectionRight && right != null -> FocusDirection.Right
                    else -> null
                }
                direction != null && event.type == KeyEventType.KeyDown && focusManager.moveFocus(direction)
            },
        decorationBox = { field -> FieldDecoration(query, hint, focused, field) },
    )
}

/**
 * `surfaceLow` pill with an `outline` hairline; focused, the border becomes `focusRing` at `strokes.focusRing` in
 * every input mode (a text field shows focus for touch and mouse too, §3.6). Search icon and hint in `onSurfaceMuted`.
 */
@Composable
private fun FieldDecoration(query: String, hint: String, focused: Boolean, field: @Composable () -> Unit) {
    val colors = TelvyTheme.colors
    val shape = TelvyTheme.shapes.pill
    val strokes = TelvyTheme.strokes
    Row(
        Modifier
            .fillMaxSize()
            .background(colors.surfaceLow, shape)
            .border(
                width = if (focused) strokes.focusRing else strokes.hairline,
                color = if (focused) colors.focusRing else colors.outline,
                shape = shape,
            )
            .padding(horizontal = TelvyTheme.spacing.m),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
    ) {
        TelvyIcon(TelvyIcon.Search, contentDescription = null, tint = colors.onSurfaceMuted)
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) {
                TelvyText(hint, style = TelvyTheme.typography.bodyLarge, color = colors.onSurfaceMuted, maxLines = 1)
            }
            field()
        }
    }
}

@Suppress("LongParameterList") // Private: state, callbacks, menu, focus targets, modifier and the safe area.
@Composable
private fun Results(
    state: SearchUiState,
    viewModel: SearchViewModel,
    focus: SearchFocus,
    callbacks: ResultCallbacks,
    menu: ResultMenu,
    modifier: Modifier,
    padding: PaddingValues,
) {
    val end = padding.calculateEndPadding(LocalLayoutDirection.current)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m)) {
        Row(
            // Above the results grid on an opaque backing: the grid scrolls under the filters, never over them.
            modifier = Modifier.scrollerChrome().fillMaxWidth().padding(end = end).testTag(SearchTags.FILTERS)
                .dpadFocusGroup(),
            horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
        ) {
            SearchFilter.entries.forEach { filter ->
                val selected = filter == state.filter
                TelvyChip(
                    label = stringResource(filter.label),
                    selected = selected,
                    onClick = { viewModel.setFilter(filter) },
                    modifier = Modifier.testTag(SearchTags.filter(filter))
                        .then(if (selected) Modifier.focusRequester(focus.chips) else Modifier),
                )
            }
        }
        val results = state.results ?: return@Column
        if (results.items.isEmpty() && results.endReached && results.error == null) {
            EmptyState(
                stringResource(Res.string.search_no_results),
                Modifier.padding(padding).testTag(SearchTags.NO_RESULTS),
                icon = TelvyIcon.Search,
            )
            return@Column
        }
        val correction = state.correction
        ContentGrid(
            state = results,
            key = ::itemKey,
            onLoadMore = viewModel::loadMore,
            onRetry = viewModel::retry,
            modifier = Modifier.fillMaxSize().testTag(SearchTags.RESULTS),
            header = correction?.let { { Correction(it) { viewModel.submit(it.text) } } },
            skeleton = CardKind.Video,
            contentPadding = padding,
        ) { item ->
            ResultCard(item, callbacks, menu, index = { results.items.indexOfFirst { it === item } })
        }
    }
}

/** The correction as an Info [TelvyNotice] whose action submits the corrected text (§3.6). */
@Composable
private fun Correction(correction: SearchCorrection, onSelect: () -> Unit) {
    val text = if (correction.isCorrected) {
        stringResource(Res.string.search_showing_results_for, correction.text)
    } else {
        stringResource(Res.string.search_did_you_mean, correction.text)
    }
    TelvyNotice(text = text, tone = TelvyTone.Info) {
        TelvyButton(
            onClick = onSelect,
            style = TelvyButtonStyle.Secondary,
            modifier = Modifier.testTag(SearchTags.CORRECTION),
        ) {
            TelvyText(correction.text, maxLines = 1)
        }
    }
}

@Composable
private fun ResultCard(item: ContentItem, callbacks: ResultCallbacks, menu: ResultMenu, index: () -> Int) {
    val tag = Modifier.testTag(SearchTags.result(itemKey(item)))
    when (item) {
        is ContentItem.VideoItem -> VideoCard(
            item.video,
            onClick = { callbacks.onOpenVideo(item.video.id) },
            modifier = tag.videoCardMenu(menu.menu, menu.host, menu.container, item.video, index()),
        )
        is ContentItem.ChannelItem ->
            ChannelCard(
                channel = item.channel,
                onClick = { callbacks.onOpenChannel(item.channel.id) },
                modifier = tag,
                subtitle = item.description,
            )
        is ContentItem.PlaylistItem ->
            PlaylistCard(item.playlist, onClick = { callbacks.onOpenPlaylist(item.playlist.id) }, modifier = tag)
    }
}

private val SearchFilter.label: StringResource
    get() = when (this) {
        SearchFilter.All -> Res.string.search_filter_all
        SearchFilter.Videos -> Res.string.search_filter_videos
        SearchFilter.Channels -> Res.string.search_filter_channels
        SearchFilter.Playlists -> Res.string.search_filter_playlists
    }

/** Test tags of the search screen nodes. */
internal object SearchTags {
    const val FIELD = "search_field"
    const val ENTRIES = "search_entries"
    const val FILTERS = "search_filters"
    const val RESULTS = "search_results"
    const val NO_RESULTS = "search_no_results"
    const val CORRECTION = "search_correction"
    const val CLEAR_HISTORY = "search_clear_history"
    const val SUGGESTION_ICON = "search_suggestion_icon"
    const val HISTORY_ICON = "search_history_icon"
    const val VOICE_BUTTON = "search_voice_button"
    const val VOICE_PANEL = "search_voice_panel"
    const val VOICE_LEVEL = "search_voice_level"
    const val VOICE_CANCEL = "search_voice_cancel"
    const val VOICE_CONTINUE = "search_voice_continue"
    const val VOICE_SETTINGS = "search_voice_settings"
    const val VOICE_RETRY = "search_voice_retry"
    const val VOICE_DENIED = "search_voice_denied"

    fun suggestion(text: String): String = "search_suggestion_$text"

    fun history(text: String): String = "search_history_$text"

    fun remove(text: String): String = "search_history_remove_$text"

    fun filter(filter: SearchFilter): String = "search_filter_${filter.name}"

    fun result(key: String): String = "search_result_$key"
}
