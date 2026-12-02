package tv.telvy.feature.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.common.Log
import tv.telvy.core.common.map
import tv.telvy.core.model.Account
import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.Video
import tv.telvy.core.ui.PageResult
import tv.telvy.core.ui.PagedList
import tv.telvy.core.ui.Pager
import tv.telvy.core.ui.component.ChannelLookup
import tv.telvy.core.ui.component.ChannelMenuHost
import tv.telvy.core.ui.component.ChannelTarget
import tv.telvy.data.auth.AccountStatus
import tv.telvy.data.auth.AuthAccount
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.YouTubeSource
import kotlin.coroutines.cancellation.CancellationException

public enum class LibrarySection { Subscriptions, History, WatchLater, Liked }

public enum class SignInPrompt {
    /** Guest, or AuthRequired(NotSignedIn): "Sign in to see …" + Sign in. */
    SignIn,

    /** AuthRequired(ReauthRequired) or the active account's status is ReauthRequired: "Sign in again" + Sign in. */
    SignInAgain,

    /** AuthRequired(SecureStorageUnavailable): explanation, no button (the sign-in screen would refuse too). */
    StorageUnavailable,
}

public enum class HistorySource { Account, Local }

public data class LibraryUiState(
    /** True until AuthRepository.loadState leaves Loading; nothing else is shown or requested meanwhile. */
    val accountLoading: Boolean,
    /** null = guest. */
    val account: Account?,
    /** Initial: Subscriptions signed in, History as guest. */
    val selected: LibrarySection,
    /** Loaded lazily on first selection; kept while the account stays the same. */
    val feeds: Map<LibrarySection, PagedList<FeedEntry>>,
    /** Subscriptions header row. */
    val channels: PagedList<Channel>,
    /** Non-null for an account section that cannot load (guest or AuthRequired); shown instead of its content. */
    val prompt: SignInPrompt?,
    /** Account when signed in, Local as guest. */
    val historySource: HistorySource,
    val confirmingClear: Boolean,
    /** "Go to channel" of the open card menu (video-card-menu §3.3); its toString() is the state name only. */
    val channelTarget: ChannelTarget? = null,
    /** One-shot: open this channel now; consumed with [LibraryViewModel.channelOpened]. */
    val channelToOpen: ChannelId? = null,
) {
    /** Counts and the selected section only: no titles, IDs, account name or e-mail (library §3.5, AC-20). */
    override fun toString(): String = "LibraryUiState(accountLoading=$accountLoading, signedIn=${account != null}, " +
        "selected=$selected, feeds=${feeds.mapValues { it.value.items.size }}, channels=${channels.items.size}, " +
        "prompt=$prompt, historySource=$historySource, confirmingClear=$confirmingClear, " +
        "channelTarget=$channelTarget, channelToOpen=${channelToOpen != null})"

    internal companion object {
        val Loading = LibraryUiState(
            accountLoading = true,
            account = null,
            selected = LibrarySection.Subscriptions,
            feeds = emptyMap(),
            channels = PagedList.initial(),
            prompt = null,
            historySource = HistorySource.Local,
            confirmingClear = false,
        )
    }
}

/**
 * Library screen state (library §3.5). Waits for the account state to load, then follows
 * [AuthRepository.activeAccount]: every account change drops all loaded sections of the previous identity.
 */
@Suppress("TooManyFunctions")
public class LibraryViewModel(
    private val youtube: AuthenticatedYouTube,
    private val auth: AuthRepository,
    private val localHistory: LocalWatchHistory,
    /** Public source for "Go to channel" lookups only (video-card-menu §3.3); lazy, so Koin start creates no client. */
    source: YouTubeSource,
) : ViewModel(), ChannelMenuHost {
    private val mutableState = MutableStateFlow(LibraryUiState.Loading)
    public val state: StateFlow<LibraryUiState> = mutableState.asStateFlow()

    /** "Go to channel" of the open card menu (video-card-menu §3.2); reset on every identity switch. */
    private val channels = ChannelLookup(viewModelScope, { id -> source.videoDetails(id).map { it.video } })

    private var identity: Identity? = null
    private var loadState = AuthLoadState.Loading
    private var accounts: List<AuthAccount> = emptyList()

    init {
        viewModelScope.launch {
            channels.target.collect { target -> mutableState.update { it.copy(channelTarget = target) } }
        }
        viewModelScope.launch {
            channels.toOpen.collect { channel -> mutableState.update { it.copy(channelToOpen = channel) } }
        }
        viewModelScope.launch {
            auth.loadState.first { it != AuthLoadState.Loading }
            // A trigger only: the current values are read load state first (see AuthRepository.loadState), so a stale
            // pair from combine can never show a signed-in user as a guest.
            combine(auth.loadState, auth.accounts, auth.activeAccount) { _, _, _ -> }.collect {
                loadState = auth.loadState.value
                accounts = auth.accounts.value
                val active = auth.activeAccount.value
                if (identity == null || identity?.account?.id != active?.id) switchTo(active) else publish()
            }
        }
    }

    public fun select(section: LibrarySection) {
        val current = identity ?: return
        mutableState.update { it.copy(selected = section, confirmingClear = false) }
        current.load(section)
        publish()
    }

    public fun loadMore() {
        identity?.pagers?.get(mutableState.value.selected)?.loadNext()
    }

    public fun loadMoreChannels() {
        identity?.channels?.loadNext()
    }

    public fun retry() {
        val current = identity ?: return
        val selected = mutableState.value.selected
        current.pagers[selected]?.retry()
        if (selected == LibrarySection.Subscriptions) current.channels?.retry()
    }

    public fun refresh() {
        val current = identity ?: return
        current.pagers.values.forEach { it.refresh() }
        current.channels?.refresh()
    }

    public fun requestClearHistory() {
        if (mutableState.value.historySource == HistorySource.Local) {
            mutableState.update { it.copy(confirmingClear = true) }
        }
    }

    public fun confirmClearHistory() {
        if (!mutableState.value.confirmingClear) return
        mutableState.update { it.copy(confirmingClear = false) }
        if (identity?.account != null) return
        viewModelScope.launch {
            @Suppress("TooGenericExceptionCaught")
            try {
                localHistory.clear(HistoryOwner.Guest)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG) { "Clearing history failed: ${e::class.simpleName}" }
            }
        }
    }

    public fun cancelClearHistory() {
        mutableState.update { it.copy(confirmingClear = false) }
    }

    override fun prepareChannel(video: Video): Unit = channels.prepare(video)

    override fun openChannel(video: Video): Unit = channels.open(video)

    override fun closeChannel(): Unit = channels.close()

    override fun channelOpened(): Unit = channels.opened()

    override fun toString(): String = "LibraryViewModel"

    private fun switchTo(account: Account?) {
        val first = identity == null
        channels.reset()
        identity?.scope?.cancel()
        val next = Identity(account)
        identity = next
        mutableState.update {
            it.copy(
                accountLoading = false,
                account = account,
                selected = if (first) {
                    if (account != null) LibrarySection.Subscriptions else LibrarySection.History
                } else {
                    it.selected
                },
                feeds = emptyMap(),
                channels = PagedList.initial(),
                historySource = if (account != null) HistorySource.Account else HistorySource.Local,
                confirmingClear = false,
            )
        }
        next.load(mutableState.value.selected)
        publish()
    }

    /** Recomputes the prompt of the selected section from the current identity and its loaded data. */
    private fun publish() {
        mutableState.update { it.copy(prompt = promptFor(it)) }
    }

    private fun promptFor(state: LibraryUiState): SignInPrompt? {
        val account = state.account
        return when {
            state.accountLoading -> null
            account == null -> guestPrompt(state.selected)
            accounts.any { it.account.id == account.id && it.status == AccountStatus.ReauthRequired } ->
                SignInPrompt.SignInAgain
            else -> listOfNotNull(
                state.feeds[state.selected]?.error,
                state.channels.error.takeIf { state.selected == LibrarySection.Subscriptions },
            ).firstNotNullOfOrNull { (it as? AppError.AuthRequired)?.reason?.toPrompt() }
        }
    }

    private fun guestPrompt(section: LibrarySection): SignInPrompt? = when {
        section == LibrarySection.History -> null
        loadState == AuthLoadState.StorageUnavailable -> SignInPrompt.StorageUnavailable
        else -> SignInPrompt.SignIn
    }

    /** Everything loaded for one identity; cancelled as a whole when the account changes. */
    private inner class Identity(val account: Account?) {
        val scope = CoroutineScope(viewModelScope.coroutineContext + Job(viewModelScope.coroutineContext[Job]))
        val pagers = mutableMapOf<LibrarySection, Pager<FeedEntry, PageToken>>()
        var channels: Pager<Channel, PageToken>? = null
        private val started = mutableSetOf<LibrarySection>()

        fun load(section: LibrarySection) {
            if (!started.add(section)) return
            if (account == null) {
                if (section == LibrarySection.History) observeLocal()
                return
            }
            val pager = Pager<FeedEntry, PageToken>(scope, key = { it.item.key() }) { cursor ->
                page(section.name) { fetch(section, cursor) }
            }
            pagers[section] = pager
            scope.launch { pager.state.collect { feed -> setFeed(section, feed) } }
            pager.loadNext()
            if (section == LibrarySection.Subscriptions) {
                val row = Pager<Channel, PageToken>(scope, key = { it.id }) { cursor ->
                    page("channels") { youtube.subscribedChannels(cursor) }
                }
                channels = row
                scope.launch {
                    row.state.collect { list ->
                        mutableState.update { it.copy(channels = list) }
                        publish()
                    }
                }
                row.loadNext()
            }
        }

        private fun observeLocal() {
            scope.launch {
                localHistory.observe(HistoryOwner.Guest)
                    .catch { e ->
                        Log.w(TAG) { "Local history failed: ${e::class.simpleName}" }
                        emit(emptyList())
                    }
                    .distinctUntilChanged()
                    .collect { entries ->
                        val list = PagedList(
                            entries.map { it.toFeedEntry() },
                            isLoading = false,
                            error = null,
                            endReached = true,
                        )
                        setFeed(LibrarySection.History, list)
                    }
            }
        }

        private fun setFeed(section: LibrarySection, feed: PagedList<FeedEntry>) {
            mutableState.update { it.copy(feeds = it.feeds + (section to feed)) }
            publish()
        }

        private suspend fun fetch(section: LibrarySection, cursor: PageToken?): AppResult<Page<FeedEntry>> =
            when (section) {
                LibrarySection.Subscriptions -> youtube.subscriptionsFeed(cursor)
                LibrarySection.History -> youtube.history(cursor)
                LibrarySection.WatchLater -> youtube.playlistEntries(WatchLater, cursor)
                LibrarySection.Liked -> youtube.playlistEntries(Liked, cursor)
            }
    }

    private companion object {
        const val TAG = "Library"
        val WatchLater = PlaylistId("WL")
        val Liked = PlaylistId("LL")

        suspend fun <T> page(
            what: String,
            load: suspend () -> AppResult<Page<T>>,
        ): AppResult<PageResult<T, PageToken>> {
            val result = load()
            if (result is AppResult.Failure) Log.w(TAG) { "$what failed: ${result.error::class.simpleName}" }
            return result.map { PageResult(it.items, it.next) }
        }
    }
}

internal fun AuthRequiredReason.toPrompt(): SignInPrompt = when (this) {
    AuthRequiredReason.NotSignedIn -> SignInPrompt.SignIn
    AuthRequiredReason.ReauthRequired -> SignInPrompt.SignInAgain
    AuthRequiredReason.SecureStorageUnavailable -> SignInPrompt.StorageUnavailable
}

internal fun ContentItem.key(): String = when (this) {
    is ContentItem.VideoItem -> "v:${video.id.value}"
    is ContentItem.ChannelItem -> "c:${channel.id.value}"
    is ContentItem.PlaylistItem -> "p:${playlist.id.value}"
}
