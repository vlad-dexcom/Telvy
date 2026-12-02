package tv.telvy.feature.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.map
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.Video
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.Settings
import tv.telvy.core.ui.PageResult
import tv.telvy.core.ui.PagedList
import tv.telvy.core.ui.Pager
import tv.telvy.core.ui.component.ChannelLookup
import tv.telvy.core.ui.component.ChannelMenuHost
import tv.telvy.core.ui.component.ChannelTarget
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.SearchFilter
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.feature.search.voice.MicPermission
import tv.telvy.feature.search.voice.MicPermissionResult
import tv.telvy.feature.search.voice.NoVoiceInput
import tv.telvy.feature.search.voice.VoiceError
import tv.telvy.feature.search.voice.VoiceEvent
import tv.telvy.feature.search.voice.VoiceInput
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Voice input state of the Search screen (voice-search §3.2). */
public sealed interface VoiceUiState {
    /** No VoiceInput available: no mic button. */
    public data object Hidden : VoiceUiState

    /** Mic button shown. */
    public data object Idle : VoiceUiState

    /** In-app explanation before re-asking (after a denial). */
    public data object Rationale : VoiceUiState

    /** "Microphone access is off" + Open settings. */
    public data object PermissionBlocked : VoiceUiState

    public data class Listening(val partial: String, val level: Float) : VoiceUiState {
        // The transcript never ends up in logs through toString() (AC-9).
        override fun toString(): String = "Listening(partial=${partial.length}, level=$level)"
    }

    public data class Failed(val error: VoiceError) : VoiceUiState
}

/** "Showing results for" ([isCorrected]) vs "Did you mean". */
public data class SearchCorrection(val text: String, val isCorrected: Boolean)

public data class SearchUiState(
    val query: String,
    val filter: SearchFilter,
    /** Empty when disabled, failed, or query blank. */
    val suggestions: List<String>,
    /** Filtered by the query prefix (case-insensitive). */
    val history: List<String>,
    val submittedQuery: String?,
    /** Null before the first submit. */
    val results: PagedList<ContentItem>?,
    val correction: SearchCorrection?,
    val voice: VoiceUiState = VoiceUiState.Hidden,
    /** The last permission request was denied: show `search_voice_permission_denied` (voice-search §3.2). */
    val voicePermissionDenied: Boolean = false,
    /** Incremented by every search (new query or filter): part of a result card menu's container key. */
    val generation: Int = 0,
    /** "Go to channel" of the open card menu (video-card-menu §3.3); its toString() is the state name only. */
    val channelTarget: ChannelTarget? = null,
    /** One-shot: open this channel now; consumed with [SearchViewModel.channelOpened]. */
    val channelToOpen: ChannelId? = null,
) {
    // The typed text is private: it never ends up in logs through toString() (§3.5, AC-22; voice-search AC-9).
    override fun toString(): String =
        "SearchUiState(filter=$filter, suggestions=${suggestions.size}, history=${history.size}, " +
            "submitted=${submittedQuery != null}, results=${results?.items?.size}, correction=${correction != null}, " +
            "voice=$voice, voicePermissionDenied=$voicePermissionDenied, generation=$generation, " +
            "channelTarget=$channelTarget, channelToOpen=${channelToOpen != null})"
}

@Suppress("TooManyFunctions") // The §3.5 API plus voice-search §3.2.
public class SearchViewModel(
    private val source: YouTubeSource,
    private val history: SearchHistoryRepository,
    private val settings: Settings,
    private val voice: VoiceInput = NoVoiceInput,
    private val requests: SearchRequests = SearchRequests(),
) : ViewModel(), ChannelMenuHost {
    private val mutableState = MutableStateFlow(
        SearchUiState(
            query = "",
            filter = SearchFilter.All,
            suggestions = emptyList(),
            history = emptyList(),
            submittedQuery = null,
            results = null,
            correction = null,
            voice = if (voice.isAvailable()) VoiceUiState.Idle else VoiceUiState.Hidden,
        ),
    )
    public val state: StateFlow<SearchUiState> = mutableState.asStateFlow()

    private var allHistory = emptyList<String>()
    private var suggestionsJob: Job? = null
    private var searchScope: CoroutineScope? = null
    private var pager: Pager<ContentItem, PageToken>? = null
    private var voiceJob: Job? = null

    /** Field text before the running voice session; restored when it is cancelled or fails. */
    private var textBeforeVoice = ""

    /** "Go to channel" of the open card menu (video-card-menu §3.2). */
    private val channels = ChannelLookup(viewModelScope, { id -> source.videoDetails(id).map { it.video } })

    init {
        viewModelScope.launch {
            channels.target.collect { target -> mutableState.update { it.copy(channelTarget = target) } }
        }
        viewModelScope.launch {
            channels.toOpen.collect { channel -> mutableState.update { it.copy(channelToOpen = channel) } }
        }
        viewModelScope.launch {
            history.observe().collect { entries ->
                allHistory = entries
                mutableState.update { it.copy(history = entries.matching(it.query)) }
            }
        }
    }

    public fun onQueryChange(query: String) {
        mutableState.update { it.copy(query = query, history = allHistory.matching(query)) }
        requestSuggestions(normalizeQuery(query))
    }

    public fun submit(query: String = state.value.query) {
        submit(query, writeHistory = true)
    }

    private fun submit(query: String, writeHistory: Boolean) {
        val normalized = normalizeQuery(query)
        if (normalized.isEmpty()) return
        suggestionsJob?.cancel()
        mutableState.update {
            it.copy(
                query = normalized,
                suggestions = emptyList(),
                history = allHistory.matching(normalized),
                submittedQuery = normalized,
            )
        }
        viewModelScope.launch {
            if (writeHistory && settings.get(AppSettings.SearchHistoryEnabled)) history.add(normalized)
        }
        search(normalized, state.value.filter)
    }

    /** Re-runs the submitted query. */
    public fun setFilter(filter: SearchFilter) {
        if (filter == state.value.filter) return
        mutableState.update { it.copy(filter = filter) }
        state.value.submittedQuery?.let { search(it, filter) }
    }

    public fun loadMore() {
        pager?.loadNext()
    }

    public fun retry() {
        pager?.retry()
    }

    public fun removeFromHistory(query: String) {
        viewModelScope.launch { history.remove(query) }
    }

    public fun clearHistory() {
        viewModelScope.launch { history.clear() }
    }

    /** Mic button / remote key (voice-search §3.2): permission flow, then one recognition session. */
    public fun startVoice() {
        if (voiceJob?.isActive == true) return
        if (!voice.isAvailable()) {
            mutableState.update { it.copy(voice = VoiceUiState.Hidden, voicePermissionDenied = false) }
            return
        }
        mutableState.update { it.copy(voicePermissionDenied = false) }
        when (voice.micPermission()) {
            MicPermission.Granted -> launchVoice(request = false)
            MicPermission.NotGranted -> launchVoice(request = true)
            MicPermission.NotGrantedShowRationale -> mutableState.update { it.copy(voice = VoiceUiState.Rationale) }
        }
    }

    /** "Continue" on the rationale panel. */
    public fun confirmVoiceRationale() {
        if (state.value.voice == VoiceUiState.Rationale) launchVoice(request = true)
    }

    /** Cancel / Back / leaving Search: stops a running session and restores the text, or dismisses a panel. */
    public fun cancelVoice() {
        val job = voiceJob
        voiceJob = null
        val wasListening = state.value.voice is VoiceUiState.Listening
        job?.cancel()
        mutableState.update {
            val restored = if (wasListening) textBeforeVoice else it.query
            it.copy(
                query = restored,
                history = allHistory.matching(restored),
                voice = availableVoiceState(it.voice),
            )
        }
    }

    /** "Open settings" on the PermissionBlocked panel; dismissed if no settings activity exists (some TV builds). */
    public fun openMicSettings() {
        if (!voice.openAppSettings()) cancelVoice()
    }

    /** Search entry: availability is re-evaluated (a RecognitionService may have been installed meanwhile). */
    internal fun refreshVoiceAvailability() {
        mutableState.update { it.copy(voice = availableVoiceState(it.voice, keepPanels = true)) }
    }

    /** Collected by SearchScreen while it is shown: hands-off from the remote key and the external entry. */
    internal suspend fun handleRequests() {
        requests.pending.filterNotNull().collect { request ->
            requests.consume(request)
            when (request) {
                SearchRequest.StartVoice -> startVoice()
                is SearchRequest.ExternalQuery -> submit(request.query, writeHistory = false)
            }
        }
    }

    private fun availableVoiceState(current: VoiceUiState, keepPanels: Boolean = false): VoiceUiState = when {
        !voice.isAvailable() -> VoiceUiState.Hidden
        keepPanels && current != VoiceUiState.Hidden -> current
        else -> VoiceUiState.Idle
    }

    private fun launchVoice(request: Boolean) {
        voiceJob = viewModelScope.launch {
            if (request) {
                when (voice.requestMicPermission()) {
                    MicPermissionResult.Granted -> Unit
                    MicPermissionResult.Denied -> {
                        mutableState.update { it.copy(voice = VoiceUiState.Idle, voicePermissionDenied = true) }
                        return@launch
                    }
                    MicPermissionResult.Blocked -> {
                        mutableState.update { it.copy(voice = VoiceUiState.PermissionBlocked) }
                        return@launch
                    }
                }
            }
            listen()
        }
    }

    private suspend fun listen() {
        suggestionsJob?.cancel()
        textBeforeVoice = state.value.query
        mutableState.update { it.copy(voice = VoiceUiState.Listening(partial = "", level = 0f)) }
        val languageTag = settings.get(AppSettings.UiLanguage).ifEmpty { null }
        val terminal = withTimeoutOrNull(VoiceSessionLimit) {
            var last: VoiceEvent? = null
            voice.listen(languageTag).collect { event -> last = onVoiceEvent(event) ?: last }
            last ?: VoiceEvent.Failed(VoiceError.Other)
        } ?: VoiceEvent.Failed(VoiceError.Timeout)
        voiceJob = null
        val text = (terminal as? VoiceEvent.Final)?.text?.let(::normalizeQuery).orEmpty()
        if (text.isNotEmpty()) {
            mutableState.update { it.copy(voice = VoiceUiState.Idle) }
            submit(text, writeHistory = true)
            return
        }
        val error = (terminal as? VoiceEvent.Failed)?.error ?: VoiceError.NoMatch
        // Error type only: never the transcript (AC-9).
        Log.d(Tag) { "voice failed: $error" }
        mutableState.update {
            it.copy(
                query = textBeforeVoice,
                history = allHistory.matching(textBeforeVoice),
                voice = when (error) {
                    VoiceError.PermissionDenied -> VoiceUiState.PermissionBlocked
                    VoiceError.Unavailable -> VoiceUiState.Hidden
                    else -> VoiceUiState.Failed(error)
                },
            )
        }
    }

    /** Applies a non-terminal event; returns the event if it is terminal. */
    private fun onVoiceEvent(event: VoiceEvent): VoiceEvent? {
        when (event) {
            VoiceEvent.Ready -> Unit
            is VoiceEvent.Level -> mutableState.update { state ->
                val listening = state.voice as? VoiceUiState.Listening ?: return@update state
                state.copy(voice = listening.copy(level = event.level.coerceIn(0f, 1f)))
            }
            // onQueryChange semantics without suggestion requests.
            is VoiceEvent.Partial -> mutableState.update { state ->
                val listening = state.voice as? VoiceUiState.Listening ?: return@update state
                state.copy(
                    query = event.text,
                    history = allHistory.matching(event.text),
                    voice = listening.copy(partial = event.text),
                )
            }
            is VoiceEvent.Final, is VoiceEvent.Failed -> return event
        }
        return null
    }

    private fun requestSuggestions(query: String) {
        suggestionsJob?.cancel()
        if (query.isEmpty()) {
            mutableState.update { it.copy(suggestions = emptyList()) }
            return
        }
        suggestionsJob = viewModelScope.launch {
            delay(SuggestionDebounce)
            val suggestions = if (settings.get(AppSettings.SearchSuggestionsEnabled)) {
                when (val result = source.searchSuggestions(query)) {
                    is AppResult.Success -> result.value
                    is AppResult.Failure -> emptyList<String>().also { logFailure("suggestions", result.error) }
                }
            } else {
                emptyList()
            }
            mutableState.update { it.copy(suggestions = suggestions) }
        }
    }

    private fun search(query: String, filter: SearchFilter) {
        searchScope?.cancel()
        val scope = CoroutineScope(viewModelScope.coroutineContext + Job(viewModelScope.coroutineContext[Job]))
        val newPager = Pager<ContentItem, PageToken>(scope, key = ::itemKey) { cursor ->
            val result = source.search(query, filter, cursor)
            when (result) {
                is AppResult.Failure -> logFailure("search", result.error)
                is AppResult.Success -> if (cursor == null) {
                    val correction = result.value.suggestion?.let { SearchCorrection(it, result.value.isCorrected) }
                    mutableState.update { it.copy(correction = correction) }
                }
            }
            result.map { PageResult(it.items, it.next) }
        }
        searchScope = scope
        pager = newPager
        mutableState.update {
            it.copy(results = PagedList.initial(), correction = null, generation = it.generation + 1)
        }
        scope.launch { newPager.state.collect { results -> mutableState.update { it.copy(results = results) } } }
        newPager.loadNext()
    }

    override fun prepareChannel(video: Video): Unit = channels.prepare(video)

    override fun openChannel(video: Video): Unit = channels.open(video)

    override fun closeChannel(): Unit = channels.close()

    override fun channelOpened(): Unit = channels.opened()

    public companion object {
        public val SuggestionDebounce: Duration = 300.milliseconds
        public const val MAX_QUERY_LENGTH: Int = 200

        /** A voice session is cancelled with [VoiceError.Timeout] after this (voice-search §3.2). */
        public val VoiceSessionLimit: Duration = 15.seconds
        private const val Tag = "Search"

        // Error type only: the query, the error message and the cause may all contain the search text (§3.5).
        private fun logFailure(what: String, error: AppError) {
            Log.w(Tag) { "$what failed: ${error::class.simpleName}" }
        }
    }
}

private val Whitespace = Regex("\\s+")

/** Trimmed, whitespace collapsed, truncated to [SearchViewModel.MAX_QUERY_LENGTH]; "" for a blank query. */
internal fun normalizeQuery(raw: String): String =
    raw.trim().replace(Whitespace, " ").take(SearchViewModel.MAX_QUERY_LENGTH).trimEnd()

private fun List<String>.matching(query: String): List<String> {
    val prefix = normalizeQuery(query)
    return if (prefix.isEmpty()) this else filter { it.startsWith(prefix, ignoreCase = true) }
}

internal fun itemKey(item: ContentItem): String = when (item) {
    is ContentItem.VideoItem -> "video:${item.video.id.value}"
    is ContentItem.ChannelItem -> "channel:${item.channel.id.value}"
    is ContentItem.PlaylistItem -> "playlist:${item.playlist.id.value}"
}
