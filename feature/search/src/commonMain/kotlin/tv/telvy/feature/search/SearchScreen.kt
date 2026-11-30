package tv.telvy.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key as composeKey
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyChip
import tv.telvy.core.designsystem.component.TelvyMessage
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_cancel
import tv.telvy.core.resources.action_retry
import tv.telvy.core.resources.search_did_you_mean
import tv.telvy.core.resources.search_field_description
import tv.telvy.core.resources.search_field_hint
import tv.telvy.core.resources.search_filter_all
import tv.telvy.core.resources.search_filter_channels
import tv.telvy.core.resources.search_filter_playlists
import tv.telvy.core.resources.search_filter_videos
import tv.telvy.core.resources.search_history_clear
import tv.telvy.core.resources.search_history_remove
import tv.telvy.core.resources.search_history_title
import tv.telvy.core.resources.search_no_results
import tv.telvy.core.resources.search_showing_results_for
import tv.telvy.core.resources.search_suggestions_title
import tv.telvy.core.resources.search_voice_button
import tv.telvy.core.resources.search_voice_continue
import tv.telvy.core.resources.search_voice_error_audio
import tv.telvy.core.resources.search_voice_error_busy
import tv.telvy.core.resources.search_voice_error_network
import tv.telvy.core.resources.search_voice_error_other
import tv.telvy.core.resources.search_voice_listening
import tv.telvy.core.resources.search_voice_no_match
import tv.telvy.core.resources.search_voice_open_settings
import tv.telvy.core.resources.search_voice_permission_blocked
import tv.telvy.core.resources.search_voice_permission_denied
import tv.telvy.core.resources.search_voice_rationale
import tv.telvy.core.ui.ChannelCard
import tv.telvy.core.ui.ContentGrid
import tv.telvy.core.ui.PlaylistCard
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.VideoCard
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.SearchFilter
import tv.telvy.feature.search.voice.VoiceError

private val EntriesWidth = 320.dp
private val VoiceBackKeys = setOf(Key.Back, Key.Escape)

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
@Composable
public fun SearchScreen(
    viewModel: SearchViewModel,
    onOpenVideo: (VideoId) -> Unit,
    onOpenChannel: (ChannelId) -> Unit,
    onOpenPlaylist: (PlaylistId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val info = LocalAdaptiveInfo.current
    val compact = info.windowSizeClass.width == WindowWidthSizeClass.Compact
    val focus = remember { SearchFocus() }
    val hasEntries = state.suggestions.isNotEmpty() || state.history.isNotEmpty()
    val callbacks = ResultCallbacks(onOpenVideo, onOpenChannel, onOpenPlaylist)
    val showResults = state.results != null && state.query == state.submittedQuery
    // What is composed below the field decides the Down targets (a FocusRequester must be attached to be used).
    val showEntries = hasEntries && (!compact || !showResults)
    val showChips = !compact || showResults || !hasEntries
    val chipsTarget = if (showChips) focus.chips else FocusRequester.Default
    val micShown = state.voice != VoiceUiState.Hidden
    val panelShown = state.voice.hasPanel
    LaunchedEffect(viewModel) {
        viewModel.refreshVoiceAvailability()
        viewModel.handleRequests()
    }
    DisposableEffect(viewModel) { onDispose { viewModel.cancelVoice() } }
    VoiceFocusReturn(panelShown, micShown && info.deviceType != DeviceType.Phone, focus.mic)
    Column(
        modifier.fillMaxSize().onKeyEvent { event ->
            // Back on the voice panel cancels/dismisses it before it reaches the app's back handling (§3.2).
            if (!viewModel.state.value.voice.hasPanel || event.key !in VoiceBackKeys) return@onKeyEvent false
            if (event.type == KeyEventType.KeyUp) viewModel.cancelVoice()
            true
        },
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
        ) {
            SearchField(
                query = state.query,
                onQueryChange = viewModel::onQueryChange,
                onSubmit = { viewModel.submit() },
                down = if (showEntries) focus.entries else chipsTarget,
                right = if (micShown && info.deviceType == DeviceType.Tv) focus.mic else null,
                initialFocus = info.deviceType != DeviceType.Phone && state.results == null,
                modifier = Modifier.weight(1f),
            )
            if (micShown) {
                TelvyButton(
                    onClick = viewModel::startVoice,
                    style = TelvyButtonStyle.Secondary,
                    modifier = Modifier.testTag(SearchTags.VOICE_BUTTON).focusRequester(focus.mic),
                ) {
                    TelvyIcon(TelvyIcon.Mic, contentDescription = stringResource(Res.string.search_voice_button))
                }
            }
        }
        VoicePanel(state, viewModel)
        when {
            !compact -> Row(horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.l)) {
                Entries(state, viewModel, focus.entries, chipsTarget, Modifier.width(EntriesWidth).fillMaxHeight())
                Results(state, viewModel, focus, callbacks, Modifier.weight(1f))
            }
            showChips -> Results(state, viewModel, focus, callbacks, Modifier.fillMaxSize())
            else -> Entries(state, viewModel, focus.entries, chipsTarget, Modifier.fillMaxSize())
        }
    }
}

private class SearchFocus {
    val entries = FocusRequester()
    val chips = FocusRequester()
    val mic = FocusRequester()
}

private val VoiceUiState.hasPanel: Boolean
    get() = this is VoiceUiState.Listening || this == VoiceUiState.Rationale ||
        this == VoiceUiState.PermissionBlocked || this is VoiceUiState.Failed

/** When the voice panel (which held focus) closes, focus returns to the mic button. */
@Composable
private fun VoiceFocusReturn(panelShown: Boolean, enabled: Boolean, mic: FocusRequester) {
    var wasShown by remember { mutableStateOf(false) }
    LaunchedEffect(panelShown) {
        if (wasShown && !panelShown && enabled) mic.requestFocus()
        wasShown = panelShown
    }
}

@Composable
private fun VoicePanel(state: SearchUiState, viewModel: SearchViewModel) {
    val voice = state.voice
    if (!voice.hasPanel) {
        if (state.voicePermissionDenied) {
            TelvyText(
                stringResource(Res.string.search_voice_permission_denied),
                color = TelvyTheme.colors.onSurfaceVariant,
                modifier = Modifier.testTag(SearchTags.VOICE_DENIED),
            )
        }
        return
    }
    val first = remember { FocusRequester() }
    val cancel = Res.string.action_cancel
    Column(
        Modifier
            .fillMaxWidth()
            .testTag(SearchTags.VOICE_PANEL)
            .border(1.dp, TelvyTheme.colors.onSurfaceVariant, TelvyTheme.shapes.medium)
            .padding(TelvyTheme.spacing.m)
            .dpadFocusGroup(restoreFocus = false),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
    ) {
        TelvyText(stringResource(voice.message))
        if (voice is VoiceUiState.Listening) VoiceLevel(voice.level)
        Row(horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s)) {
            // key(voice::class): a new panel kind gets its own initial focus.
            composeKey(voice::class) {
                when (voice) {
                    is VoiceUiState.Listening -> Unit
                    VoiceUiState.Rationale -> PanelButton(
                        Res.string.search_voice_continue,
                        viewModel::confirmVoiceRationale,
                        Modifier.testTag(SearchTags.VOICE_CONTINUE).initialFocus(first),
                    )
                    VoiceUiState.PermissionBlocked -> PanelButton(
                        Res.string.search_voice_open_settings,
                        viewModel::openMicSettings,
                        Modifier.testTag(SearchTags.VOICE_SETTINGS).initialFocus(first),
                    )
                    is VoiceUiState.Failed -> PanelButton(
                        Res.string.action_retry,
                        viewModel::startVoice,
                        Modifier.testTag(SearchTags.VOICE_RETRY).initialFocus(first),
                    )
                    VoiceUiState.Hidden, VoiceUiState.Idle -> Unit
                }
                val cancelModifier = Modifier.testTag(SearchTags.VOICE_CANCEL)
                PanelButton(
                    cancel,
                    viewModel::cancelVoice,
                    if (voice is VoiceUiState.Listening) cancelModifier.initialFocus(first) else cancelModifier,
                    style = TelvyButtonStyle.Secondary,
                )
            }
        }
    }
}

@Composable
private fun PanelButton(
    label: StringResource,
    onClick: () -> Unit,
    modifier: Modifier,
    style: TelvyButtonStyle = TelvyButtonStyle.Primary,
) {
    TelvyButton(onClick = onClick, style = style, modifier = modifier) { TelvyText(stringResource(label)) }
}

@Composable
private fun VoiceLevel(level: Float) {
    val shape = TelvyTheme.shapes.medium
    Box(
        Modifier.fillMaxWidth().height(4.dp).background(TelvyTheme.colors.onSurfaceVariant, shape)
            .testTag(SearchTags.VOICE_LEVEL),
    ) {
        Box(Modifier.fillMaxWidth(level.coerceIn(0f, 1f)).height(4.dp).background(TelvyTheme.colors.primary, shape))
    }
}

private val VoiceUiState.message: StringResource
    get() = when (this) {
        VoiceUiState.Rationale -> Res.string.search_voice_rationale
        VoiceUiState.PermissionBlocked -> Res.string.search_voice_permission_blocked
        is VoiceUiState.Failed -> when (error) {
            VoiceError.NoMatch, VoiceError.Timeout -> Res.string.search_voice_no_match
            VoiceError.Network -> Res.string.search_voice_error_network
            VoiceError.Busy -> Res.string.search_voice_error_busy
            VoiceError.Audio -> Res.string.search_voice_error_audio
            VoiceError.PermissionDenied, VoiceError.Unavailable, VoiceError.Other -> Res.string.search_voice_error_other
        }
        else -> Res.string.search_voice_listening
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
    val shape = TelvyTheme.shapes.medium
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
            .testTag(SearchTags.FIELD)
            .semantics { contentDescription = description }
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
        decorationBox = { field ->
            Row(
                Modifier
                    .border(
                        width = if (focused) 2.dp else 1.dp,
                        color = if (focused) colors.primary else colors.onSurfaceVariant,
                        shape = shape,
                    )
                    .padding(horizontal = TelvyTheme.spacing.m, vertical = TelvyTheme.spacing.s),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
            ) {
                TelvyIcon(TelvyIcon.Search, contentDescription = null)
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) TelvyText(hint, color = colors.onSurfaceVariant, maxLines = 1)
                    field()
                }
            }
        },
    )
}

@Composable
private fun Entries(
    state: SearchUiState,
    viewModel: SearchViewModel,
    first: FocusRequester,
    chips: FocusRequester,
    modifier: Modifier,
) {
    val removeLabel = Res.string.search_history_remove
    val lastDown = Modifier.focusProperties { down = chips }
    LazyColumn(
        modifier = modifier.testTag(SearchTags.ENTRIES).dpadFocusGroup(),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
    ) {
        var firstPending = true
        fun Modifier.firstEntry(): Modifier =
            if (firstPending) focusRequester(first).also { firstPending = false } else this
        if (state.suggestions.isNotEmpty()) {
            sectionTitle(Res.string.search_suggestions_title)
            state.suggestions.forEachIndexed { index, suggestion ->
                val isLast = state.history.isEmpty() && index == state.suggestions.lastIndex
                val entryModifier = Modifier.firstEntry().then(if (isLast) lastDown else Modifier)
                item(key = "suggestion:$suggestion") {
                    Entry(
                        text = suggestion,
                        onClick = { viewModel.submit(suggestion) },
                        modifier = entryModifier.testTag(SearchTags.suggestion(suggestion)),
                    )
                }
            }
        }
        if (state.history.isNotEmpty()) {
            sectionTitle(Res.string.search_history_title)
            state.history.forEach { entry ->
                val entryModifier = Modifier.firstEntry()
                item(key = "history:$entry") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Entry(
                            text = entry,
                            onClick = { viewModel.submit(entry) },
                            modifier = entryModifier.weight(1f).testTag(SearchTags.history(entry)),
                        )
                        TelvyButton(
                            onClick = { viewModel.removeFromHistory(entry) },
                            style = TelvyButtonStyle.Secondary,
                            modifier = Modifier.testTag(SearchTags.remove(entry)),
                        ) {
                            TelvyIcon(
                                TelvyIcon.Close,
                                contentDescription = stringResource(removeLabel, entry),
                            )
                        }
                    }
                }
            }
            item(key = "clear") {
                TelvyButton(
                    onClick = viewModel::clearHistory,
                    style = TelvyButtonStyle.Secondary,
                    modifier = lastDown.testTag(SearchTags.CLEAR_HISTORY),
                ) {
                    TelvyText(stringResource(Res.string.search_history_clear))
                }
            }
        }
    }
}

private fun LazyListScope.sectionTitle(title: StringResource) {
    item(key = "title:${title.key}") {
        TelvyText(
            text = stringResource(title),
            style = TelvyTheme.typography.titleMedium,
            modifier = Modifier.padding(vertical = TelvyTheme.spacing.xs),
        )
    }
}

@Composable
private fun Entry(text: String, onClick: () -> Unit, modifier: Modifier) {
    TelvyButton(onClick = onClick, style = TelvyButtonStyle.Secondary, modifier = modifier.fillMaxWidth()) {
        TelvyText(text, maxLines = 1, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun Results(
    state: SearchUiState,
    viewModel: SearchViewModel,
    focus: SearchFocus,
    callbacks: ResultCallbacks,
    modifier: Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m)) {
        Row(
            modifier = Modifier.testTag(SearchTags.FILTERS).dpadFocusGroup(),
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
            TelvyMessage(stringResource(Res.string.search_no_results), Modifier.testTag(SearchTags.NO_RESULTS))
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
        ) { item ->
            ResultCard(item, callbacks)
        }
    }
}

@Composable
private fun Correction(correction: SearchCorrection, onSelect: () -> Unit) {
    val text = if (correction.isCorrected) {
        stringResource(Res.string.search_showing_results_for, correction.text)
    } else {
        stringResource(Res.string.search_did_you_mean, correction.text)
    }
    TelvyButton(
        onClick = onSelect,
        style = TelvyButtonStyle.Secondary,
        modifier = Modifier.testTag(SearchTags.CORRECTION),
    ) {
        TelvyText(text)
    }
}

@Composable
private fun ResultCard(item: ContentItem, callbacks: ResultCallbacks) {
    val tag = Modifier.testTag(SearchTags.result(itemKey(item)))
    when (item) {
        is ContentItem.VideoItem ->
            VideoCard(item.video, onClick = { callbacks.onOpenVideo(item.video.id) }, modifier = tag)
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
