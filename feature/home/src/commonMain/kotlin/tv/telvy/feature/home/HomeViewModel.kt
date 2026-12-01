package tv.telvy.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.common.Log
import tv.telvy.core.common.map
import tv.telvy.core.model.Video
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.home_fallback_query_gaming
import tv.telvy.core.resources.home_fallback_query_movies
import tv.telvy.core.resources.home_fallback_query_music
import tv.telvy.core.resources.home_fallback_query_podcasts
import tv.telvy.core.ui.PageResult
import tv.telvy.core.ui.PagedList
import tv.telvy.core.ui.Pager
import tv.telvy.core.ui.isRetryable
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedChip
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.FeedSection
import tv.telvy.data.youtube.api.HomeFeed
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.SearchFilter
import tv.telvy.data.youtube.api.TrendingCategory
import tv.telvy.data.youtube.api.WatchProgress
import tv.telvy.data.youtube.api.YouTubeSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Home state (features-public §3.4, home-personalized §3.4). Waits for the account state (bounded by
 * [accountLoadTimeout]), then follows the active account: a signed-in user gets the account's YouTube home with chips,
 * a guest (or a signed-in user whose feed cannot load) the public trending sections. Every identity change cancels
 * all personal work and starts a new feed generation; a result of an older generation is never applied.
 */
@Suppress("TooManyFunctions", "LongParameterList")
public class HomeViewModel(
    private val source: YouTubeSource,
    /** Resolved once, off the main thread (wiring, §3.6). Throwing → treated as guest (logged by type). */
    auth: suspend () -> AuthRepository,
    /** Resolved once, the first time an account's feed is needed (a guest never creates it). Throwing → guest. */
    youtube: suspend () -> AuthenticatedYouTube,
    categories: List<TrendingCategory> = DefaultCategories,
    /** Search query used when a category's chart is unusable (AC-14b); null = no fallback. Default: resources. */
    private val fallbackQuery: suspend (TrendingCategory) -> String? = ::localizedFallbackQuery,
    topics: List<HomeTopic> = DefaultTopics,
    accountLoadTimeout: Duration = AccountLoadTimeout,
) : ViewModel() {
    private val hidden = MutableStateFlow(emptySet<TrendingCategory>())
    private val sections = categories.distinct().map { Section(it) }
    private val topics = topics.distinct().filter { it != HomeTopic.ForYou }
    private val core = MutableStateFlow(Core(accountLoading = true, personal = null, notice = null))

    /** Public hero of [Core.publicEpoch]; kept while the epoch is unchanged (tv-home-hero §3.2 stability). */
    private var publicHero: Pair<Int, HeroItem>? = null

    public val state: StateFlow<HomeUiState> = combine(sections.map { it.pager.state }) { states -> states.toList() }
        .combine(hidden) { states, hiddenCategories -> PublicData(states, hiddenCategories) }
        .combine(core) { public, core -> core.toUi(publicSections(public), publicHero(core)) }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            PublicData(sections.map { it.pager.state.value }, emptySet()).let { public ->
                core.value.toUi(publicSections(public), publicHero(core.value))
            },
        )

    private val authenticated = viewModelScope.async(start = CoroutineStart.LAZY) { resolve("youtube") { youtube() } }
    private var repository: AuthRepository? = null
    private var publicStarted = false

    // Identity (null = guest); unknown until the account state has loaded.
    private var identityKnown = false
    private var identity: String? = null

    /** Feed generation: incremented on every identity change and every new feed (chip selection, refresh). */
    private var generation = 0
    private var feed: Feed? = null

    // Per identity: reset on every identity change.
    private var selected: HomeChipUi = HomeChipUi.ForYou
    private var serverChips: List<FeedChip> = emptyList()
    private val hiddenTopics = mutableSetOf<HomeTopic>()

    init {
        viewModelScope.launch {
            val timeout = launch {
                delay(accountLoadTimeout)
                onAccountTimeout()
            }
            val repo = resolve("auth") { auth() }
            if (repo == null) {
                timeout.cancel()
                onIdentity(null)
                return@launch
            }
            repository = repo
            repo.loadState.first { it != AuthLoadState.Loading }
            timeout.cancel()
            // A trigger only: the current values are read load state first (AuthRepository.loadState), so a stale
            // pair from combine can never show a signed-in user as a guest. StorageUnavailable behaves as guest.
            combine(repo.loadState, repo.activeAccount) { _, _ -> }.collect {
                val loaded = repo.loadState.value == AuthLoadState.Loaded
                onIdentity(if (loaded) repo.activeAccount.value?.id else null)
            }
        }
    }

    // Public (features-public §3.4)

    /** Called when a section becomes visible; first call loads page 1, later calls load the next page. */
    public fun loadMore(category: TrendingCategory) {
        if (category in hidden.value) return
        section(category)?.loadNext()
    }

    public fun retry(category: TrendingCategory) {
        section(category)?.pager?.retry()
    }

    // Personal (home-personalized §3.4)

    /** On Enter/click only; selecting the selected chip does nothing. */
    public fun selectChip(chip: HomeChipUi) {
        val personal = core.value.personal ?: return
        if (chip == selected || chip !in personal.chips) return
        startFeed(chip, visible = true)
    }

    /** Next vertical page. */
    public fun loadMoreRows() {
        feed?.loadMore()
    }

    /** Next page of one row (`sectionItems(row.next)`). */
    public fun loadMoreInRow(key: String) {
        feed?.row(key)?.pager?.loadNext()
    }

    public fun retryRow(key: String) {
        feed?.row(key)?.pager?.retry()
    }

    /** Repeats the failed vertical page, or the selected chip's failed first page. */
    public fun retryRows() {
        feed?.retry()
    }

    /** Notice Retry: loads the For-you feed again; the public sections stay visible while it loads. */
    public fun retryPersonal() {
        if (identity == null || core.value.notice == null) return
        core.update { it.copy(notice = null) }
        startFeed(HomeChipUi.ForYou, visible = false)
    }

    /**
     * Personal: reloads the selected chip from page 1 (on ForYou also re-checks hidden topics). Public: reloads every
     * section that was loaded at least once, including the ones hidden as empty or broken.
     */
    public fun refresh() {
        if (core.value.personal != null) {
            val chip = selected
            startFeed(chip, visible = true)
            if (chip == HomeChipUi.ForYou) feed?.recheckTopics()
        } else {
            val loaded = sections.filter { it.started }
            hidden.update { it - loaded.map(Section::category).toSet() }
            loaded.forEach { it.pager.refresh() }
            // After the pagers restarted: the new epoch re-runs the hero scan on the reloading sections (§3.2).
            core.update { it.copy(publicEpoch = it.publicEpoch + 1) }
        }
    }

    override fun toString(): String = "HomeViewModel"

    private fun onAccountTimeout() {
        if (identityKnown || !core.value.accountLoading) return
        Log.i(Tag) { "account state still loading, showing public Home" }
        core.update { it.copy(accountLoading = false, publicEpoch = it.publicEpoch + 1) }
        showPublic()
    }

    /** Synchronously drops everything of the previous identity (AC-17, AC-18) before loading for the new one. */
    private fun onIdentity(id: String?) {
        if (identityKnown && id == identity) return
        identityKnown = true
        identity = id
        stopFeed()
        selected = HomeChipUi.ForYou
        serverChips = emptyList()
        hiddenTopics.clear()
        // hero = null in the same emission that clears personal (tv-home-hero §3.2, AC-6).
        core.value = Core(accountLoading = false, personal = null, notice = null, publicEpoch = nextEpoch())
        if (id == null) showPublic() else startFeed(HomeChipUi.ForYou, visible = true)
    }

    private fun showPublic() {
        if (publicStarted) return
        publicStarted = true
        sections.filter { it.category in EagerCategories }.forEach { it.loadNext() }
    }

    private fun stopFeed() {
        feed?.scope?.cancel()
        feed = null
        generation++
    }

    private fun startFeed(chip: HomeChipUi, visible: Boolean) {
        stopFeed()
        selected = chip
        val next = Feed(generation, chip, visible)
        feed = next
        next.loadFirst()
    }

    /** The account's feed cannot be shown: public Home with [notice] (AC-19). */
    private fun fallBack(notice: HomeNotice) {
        stopFeed()
        selected = HomeChipUi.ForYou
        core.update {
            it.copy(personal = null, notice = notice, personalHero = null, publicEpoch = it.publicEpoch + 1)
        }
        showPublic()
    }

    /** A resolver failure behaves as guest (#40 lesson: never load forever). */
    private fun asGuest() {
        stopFeed()
        core.value = Core(accountLoading = false, personal = null, notice = null, publicEpoch = nextEpoch())
        showPublic()
    }

    private fun chips(): List<HomeChipUi> = listOf(HomeChipUi.ForYou) +
        serverChips.map { HomeChipUi.Server(it) } +
        topics.filter { it !in hiddenTopics }.map { HomeChipUi.Topic(it) }

    private fun publish() {
        val current = feed ?: return
        if (!current.visible) return
        core.update { it.copy(personal = current.ui(), personalHero = current.hero) }
    }

    private fun nextEpoch(): Int = core.value.publicEpoch + 1

    private fun section(category: TrendingCategory): Section? = sections.firstOrNull { it.category == category }

    private fun publicSections(public: PublicData) =
        sections.zip(public.states)
            .filter { (section, _) -> section.category !in public.hidden }
            .map { (section, items) -> HomeSection(section.category, items) }

    /**
     * Public hero (tv-home-hero §3.2): null while loading the account or showing the personal feed; otherwise the
     * locked hero of the current epoch, else a new scan (locked once found). The scan reads the pagers' current
     * states, not the combined (possibly older) ones, so a new epoch never locks a hero of the replaced content.
     */
    private fun publicHero(core: Core): HeroItem? {
        val locked = publicHero?.takeIf { (epoch, _) -> epoch == core.publicEpoch }?.second
        return when {
            core.accountLoading || core.personal != null -> null
            locked != null -> locked
            else -> scanPublicHero(PublicData(sections.map { it.pager.state.value }, hidden.value))
                ?.also { publicHero = core.publicEpoch to it }
        }
    }

    /**
     * First non-live video of the settled sections in category order; waits (null) at a section still loading its
     * first page. Hidden, failed, empty and never requested sections are skipped. Without a non-live video: the
     * first video of the first section that has one (live fallback).
     */
    private fun scanPublicHero(public: PublicData): HeroItem? {
        val visible = sections.zip(public.states).filter { (section, _) -> section.category !in public.hidden }
            .map { (_, list) -> list }
        val pending = visible.indexOfFirst { it.items.isEmpty() && it.isLoading }
        val deciding = if (pending < 0) visible else visible.take(pending)
        val nonLive = deciding.firstNotNullOfOrNull { list -> list.items.firstOrNull { !it.isLive } }
        // The live fallback only once every section has settled: a loading one may still bring a non-live video.
        val fallback = deciding.firstNotNullOfOrNull { it.items.firstOrNull() }.takeIf { pending < 0 }
        return (nonLive ?: fallback)?.let { HeroItem(it, HeroKind.Trending) }
    }

    private class PublicData(val states: List<PagedList<Video>>, val hidden: Set<TrendingCategory>)

    private data class Core(
        val accountLoading: Boolean,
        val personal: PersonalHome?,
        val notice: HomeNotice?,
        /** Hero of the visible personal feed's first page (tv-home-hero §3.2). */
        val personalHero: HeroItem? = null,
        /** Incremented whenever the public hero must be chosen again (refresh, fallback, identity change). */
        val publicEpoch: Int = 0,
    ) {
        fun toUi(sections: List<HomeSection>, publicHero: HeroItem?) = HomeUiState(
            accountLoading = accountLoading,
            personal = personal,
            sections = sections,
            notice = notice,
            hero = if (personal != null) personalHero else publicHero,
        )
    }

    /** One personal feed (a chip's pages) of one generation; cancelled as a whole. */
    private inner class Feed(val generation: Int, val chip: HomeChipUi, var visible: Boolean) {
        val scope = CoroutineScope(viewModelScope.coroutineContext + Job(viewModelScope.coroutineContext[Job]))
        private val rows = mutableListOf<Row>()
        private var next: PageToken? = null
        private var firstLoaded = false
        private var loading = false
        private var error: AppError? = null
        private var rowCount = 0

        /** Chosen once, when the first page is applied (tv-home-hero §3.2); never changed by later pages. */
        var hero: HeroItem? = null
            private set

        private val isCurrent: Boolean get() = feed === this && generation == this@HomeViewModel.generation

        fun row(key: String): Row? = rows.firstOrNull { it.key == key }

        fun loadFirst() = load(null)

        fun loadMore() {
            val page = next ?: return
            if (firstLoaded && !loading && error == null) load(page)
        }

        fun retry() {
            if (loading || error == null) return
            load(if (firstLoaded) next else null)
        }

        fun ui() = PersonalHome(
            chips = chips(),
            selected = chip,
            rows = rows.map { it.ui() },
            rowsLoading = loading,
            rowsError = error,
            endReached = firstLoaded && next == null,
        )

        /** Re-checks hidden topics (AC-14a pattern): a topic whose first page has rows again is shown again. */
        fun recheckTopics() {
            hiddenTopics.toList().forEach { topic ->
                scope.launch {
                    val youtube = authenticated.await() ?: return@launch
                    val result = youtube.homeFeed(topic)
                    if (!isCurrent || result !is AppResult.Success) return@launch
                    if (result.value.sections.any { it.items.isNotEmpty() }) {
                        hiddenTopics -= topic
                        publish()
                    }
                }
            }
        }

        private fun load(page: PageToken?) {
            loading = true
            error = null
            publish()
            scope.launch {
                val youtube = authenticated.await()
                if (!isCurrent) return@launch
                if (youtube == null) {
                    asGuest()
                    return@launch
                }
                val result = if (page == null) firstPage(youtube) else youtube.homeFeedPage(page)
                if (!isCurrent) return@launch
                loading = false
                when (result) {
                    is AppResult.Success -> onPage(youtube, result.value, first = page == null)
                    is AppResult.Failure -> onFailure(result.error, first = page == null)
                }
            }
        }

        private suspend fun firstPage(youtube: AuthenticatedYouTube): AppResult<HomeFeed> = when (chip) {
            HomeChipUi.ForYou -> youtube.homeFeed(HomeTopic.ForYou)
            is HomeChipUi.Topic -> youtube.homeFeed(chip.topic)
            is HomeChipUi.Server -> youtube.homeFeedPage(chip.chip.page)
        }

        private fun onPage(youtube: AuthenticatedYouTube, page: HomeFeed, first: Boolean) {
            if (first) {
                firstLoaded = true
                if (chip == HomeChipUi.ForYou) {
                    serverChips = page.chips.distinctBy { it.title.lowercase() }.take(MaxServerChips)
                }
            }
            next = page.next
            append(youtube, page.sections)
            if (first && rows.isEmpty()) {
                when (chip) {
                    HomeChipUi.ForYou -> return fallBack(HomeNotice.PersonalEmpty)
                    is HomeChipUi.Topic -> return hideTopic(chip.topic)
                    is HomeChipUi.Server -> Unit
                }
            }
            if (first) hero = personalHero(chip, rows.flatMap { it.entries })
            visible = true
            publish()
        }

        private fun onFailure(failure: AppError, first: Boolean) {
            Log.w(Tag) { "home feed failed: ${failure::class.simpleName}" }
            val hidesTopic = failure is AppError.Parsing || !failure.isRetryable
            when {
                failure is AppError.AuthRequired -> onAuthRequired(failure.reason)
                first && chip == HomeChipUi.ForYou -> fallBack(HomeNotice.PersonalUnavailable)
                first && chip is HomeChipUi.Topic && hidesTopic -> hideTopic(chip.topic)
                else -> {
                    error = failure
                    publish()
                }
            }
        }

        private fun onAuthRequired(reason: AuthRequiredReason) {
            // Caused by an account switch: the identity handler already reloads (AC-20).
            if (reason == AuthRequiredReason.NotSignedIn && repository?.activeAccount?.value?.id != identity) return
            val reauth = reason == AuthRequiredReason.ReauthRequired
            fallBack(if (reauth) HomeNotice.SignInAgain else HomeNotice.PersonalUnavailable)
        }

        private fun hideTopic(topic: HomeTopic) {
            hiddenTopics += topic
            startFeed(HomeChipUi.ForYou, visible = true)
        }

        /** Server order; an untitled section without its own continuation continues the previous row (AC-15). */
        private fun append(youtube: AuthenticatedYouTube, sections: List<FeedSection>) {
            sections.forEach { section ->
                val previous = rows.lastOrNull()
                if (section.title.isNullOrBlank() && section.next == null && previous != null) {
                    previous.add(section.items)
                } else if (section.items.isNotEmpty()) {
                    val title = section.title?.takeIf { it.isNotBlank() }
                    val row = Row("g$generation:${rowCount++}", title, section.next, youtube)
                    row.add(section.items)
                    rows += row
                }
            }
        }

        inner class Row(val key: String, val title: String?, start: PageToken?, youtube: AuthenticatedYouTube) {
            private val items = mutableListOf<FeedEntry>()
            val entries: List<FeedEntry> get() = items
            private val keys = mutableSetOf<String>()
            val pager: Pager<FeedEntry, PageToken>? = start?.let { first ->
                Pager<FeedEntry, PageToken>(scope, key = { it.item.key() }) { cursor ->
                    val result = youtube.sectionItems(cursor ?: first)
                    if (result is AppResult.Failure) Log.w(Tag) { "row failed: ${result.error::class.simpleName}" }
                    result.map { PageResult(it.items, it.next) }
                }.also { pager -> scope.launch { pager.state.drop(1).collect { if (isCurrent) publish() } } }
            }

            fun add(entries: List<FeedEntry>) {
                items += entries.filter { keys.add(it.item.key()) }
            }

            fun ui(): PersonalRow {
                val paged = pager?.state?.value
                val all = (items + paged?.items.orEmpty()).distinctBy { it.item.key() }
                return PersonalRow(
                    key = key,
                    title = title,
                    items = PagedList(
                        items = all,
                        isLoading = paged?.isLoading == true,
                        error = paged?.error,
                        endReached = paged?.endReached ?: true,
                    ),
                )
            }
        }
    }

    private inner class Section(val category: TrendingCategory) {
        var started = false
            private set

        val pager = Pager<Video, PageToken>(viewModelScope, key = { it.id }) { cursor -> load(cursor) }

        fun loadNext() {
            started = true
            pager.loadNext()
        }

        /** Query of the search that replaces the chart on later pages; null while the chart itself is shown. */
        private var fallback: String? = null

        private suspend fun load(cursor: PageToken?): AppResult<PageResult<Video, PageToken>> {
            val query = if (cursor == null) null else fallback
            val result = if (query != null) search(query, cursor) else firstOrChartPage(cursor)
            return result.map { PageResult(it.items, it.next) }
        }

        private suspend fun firstOrChartPage(cursor: PageToken?): AppResult<Page<Video>> {
            if (cursor == null) fallback = null
            val chart = source.trending(category, cursor)
            if (chart is AppResult.Failure) Log.w(Tag) { "trending failed: ${chart.error::class.simpleName}" }
            if (cursor != null || !chart.hidesSection()) return chart
            // A chart that YouTube no longer fills or that the extractor cannot parse (NewPipe v0.27.1,
            // youtube-newpipe §8.4) is replaced by a fixed search (AC-14b); if that does not help either, the
            // category is hidden rather than shown as an empty or permanently failing row (AC-14a).
            val query = fallbackQuery(category)?.takeIf { it.isNotBlank() }
            val result = if (query == null) chart else search(query, null).also { fallback = query }
            if (result.hidesSection()) hidden.update { it + category }
            return result
        }

        private suspend fun search(query: String, cursor: PageToken?): AppResult<Page<Video>> {
            val result = source.search(query, SearchFilter.Videos, cursor)
            if (result is AppResult.Failure) Log.w(Tag) { "fallback search failed: ${result.error::class.simpleName}" }
            return result.map { found ->
                Page(found.items.filterIsInstance<ContentItem.VideoItem>().map { it.video }, found.next)
            }
        }
    }

    public companion object {
        /**
         * Live and Music first (youtube-newpipe §7 decision 8), then Gaming, MoviesAndTrailers, Podcasts
         * (§7 decision 2).
         */
        public val DefaultCategories: List<TrendingCategory> = listOf(
            TrendingCategory.Live,
            TrendingCategory.Music,
            TrendingCategory.Gaming,
            TrendingCategory.MoviesAndTrailers,
            TrendingCategory.Podcasts,
        )

        /** The TV app's fixed topic feeds (home-personalized §7 decision 2). */
        public val DefaultTopics: List<HomeTopic> =
            listOf(HomeTopic.Music, HomeTopic.Gaming, HomeTopic.News, HomeTopic.Sports)

        /** home-personalized §7 decision 7: keyring access on Desktop/Linux can be slow. */
        public val AccountLoadTimeout: Duration = 3.seconds

        private val EagerCategories = setOf(TrendingCategory.Live, TrendingCategory.Music)
        private const val MaxServerChips = 10
        private const val Tag = "Home"
    }
}

/**
 * Personal hero (tv-home-hero §3.2): the first non-live video with resumable progress, else the first video (live
 * included); null without any video.
 */
private fun personalHero(chip: HomeChipUi, entries: List<FeedEntry>): HeroItem? {
    val videos = entries.mapNotNull { entry -> (entry.item as? ContentItem.VideoItem)?.let { it.video to entry } }
    val resumable = videos.firstOrNull { (video, entry) -> !video.isLive && isResumable(video, entry.progress) }
    val first = videos.firstOrNull()?.first
    return when {
        resumable != null -> HeroItem(resumable.first, HeroKind.ContinueWatching, resumable.second.progress)
        first != null -> HeroItem(first, if (chip == HomeChipUi.ForYou) HeroKind.ForYou else HeroKind.Chip)
        else -> null
    }
}

/**
 * Library's account-progress resume rule (library §3.4 step 3, §7 decision 7; mirrors `DefaultPlaybackHistory`
 * `MinResume`/`CompletedMargin`/`COMPLETED_FRACTION`, which `:feature:home` cannot depend on): `fraction < 0.95`,
 * a known duration and `10 s ≤ position ≤ duration − 20 s`, position defaulting to `fraction × duration`.
 */
internal fun isResumable(video: Video, progress: WatchProgress?): Boolean {
    val total = video.duration
    val position = progress?.position ?: total?.times(progress?.fraction?.toDouble() ?: 0.0)
    return total != null && progress != null && position != null && progress.fraction < CompletedFraction &&
        position >= MinResume && position <= total - CompletedMargin
}

private val MinResume = 10.seconds
private val CompletedMargin = 20.seconds
private const val CompletedFraction = 0.95f

/** Resolves a lazily created dependency; a failure is logged by type only and yields null. */
private suspend fun <T> resolve(what: String, create: suspend () -> T): T? = try {
    create()
} catch (e: CancellationException) {
    throw e
} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
    Log.w("Home") { "$what unavailable: ${e::class.simpleName}" }
    null
}

internal fun ContentItem.key(): String = when (this) {
    is ContentItem.VideoItem -> "v:${video.id.value}"
    is ContentItem.ChannelItem -> "c:${channel.id.value}"
    is ContentItem.PlaylistItem -> "p:${playlist.id.value}"
}

/** First page with no videos, or a failure that retrying cannot fix (unparsable response, unavailable content). */
private fun AppResult<Page<Video>>.hidesSection(): Boolean = when (this) {
    is AppResult.Success -> value.items.isEmpty()
    is AppResult.Failure -> error is AppError.Parsing || !error.isRetryable
}

/** Default fallback queries (features-public §3.4, AC-14b): localized; Live has none. */
internal suspend fun localizedFallbackQuery(category: TrendingCategory): String? {
    val resource = when (category) {
        TrendingCategory.Live -> return null
        TrendingCategory.Music -> Res.string.home_fallback_query_music
        TrendingCategory.Gaming -> Res.string.home_fallback_query_gaming
        TrendingCategory.MoviesAndTrailers -> Res.string.home_fallback_query_movies
        TrendingCategory.Podcasts -> Res.string.home_fallback_query_podcasts
    }
    // Home must not crash because a resource cannot be read; the category is then just hidden (AC-14a).
    return try {
        getString(resource)
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        Log.w("Home") { "fallback query unavailable: ${e::class.simpleName}" }
        null
    }
}
