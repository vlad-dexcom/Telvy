package tv.telvy.feature.home

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.LogSink
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.data.auth.AccountStatus
import tv.telvy.data.auth.AuthAccount
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.FeedSection
import tv.telvy.data.youtube.api.HomeFeed
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.TrendingCategory.Live
import tv.telvy.data.youtube.api.TrendingCategory.Music
import tv.telvy.data.youtube.api.WatchProgress
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** home-personalized PR-H2: HomeViewModel personal mode (AC-12, AC-13, AC-15…AC-21, AC-26, AC-27). */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions", "LargeClass") // One test per acceptance-criterion aspect.
class HomePersonalViewModelTest {
    private val source = TrendingSource().apply {
        first[Live] = page(1..3, "l")
        first[Music] = page(1..3, "m")
    }
    private val auth = TestAuthRepository(accounts = listOf(accountA, accountB), active = accountA)
    private val youtube = FakeAuthenticatedYouTube()

    private val logs = RecordingLogSink()
    private var previousSink: LogSink = Log.sink
    private var previousLevel = Log.minLevel

    @BeforeTest
    fun installSink() {
        previousSink = Log.sink
        previousLevel = Log.minLevel
        Log.sink = logs
        Log.minLevel = LogLevel.Verbose
    }

    @AfterTest
    fun tearDown() {
        Log.sink = previousSink
        Log.minLevel = previousLevel
        Dispatchers.resetMain()
    }

    private fun TestScope.viewModel(
        repository: suspend () -> AuthRepository = { auth },
        authenticated: suspend () -> AuthenticatedYouTube = { youtube },
    ): HomeViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return HomeViewModel(source, auth = repository, youtube = authenticated, fallbackQuery = { null })
    }

    /** Collects every state emission (in order) from now on. */
    private fun TestScope.record(vm: HomeViewModel): List<HomeUiState> {
        val seen = mutableListOf<HomeUiState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { seen += it } }
        return seen
    }

    private val HomeViewModel.personal: PersonalHome get() = assertNotNull(state.value.personal)

    private fun HomeViewModel.titles() = personal.rows.map { it.title }

    private fun PersonalRow.ids() = items.items.map { (it.item as ContentItem.VideoItem).video.id }

    private fun ids(range: IntRange, prefix: String) = range.map { video(it, prefix).id }

    /** Everything visible in a state: row titles, item IDs and titles, server chip titles. */
    private fun HomeUiState.personalStrings(): List<String> = personal?.let { home ->
        home.rows.flatMap { row ->
            listOfNotNull(row.title) + row.items.items.flatMap { it.strings() }
        } + home.chips.filterIsInstance<HomeChipUi.Server>().map { it.chip.title }
    }.orEmpty()

    private fun FeedEntry.strings(): List<String> = when (val item = item) {
        is ContentItem.VideoItem -> listOf(item.video.id.value, item.video.title)
        is ContentItem.ChannelItem -> listOf(item.channel.id.value)
        is ContentItem.PlaylistItem -> listOf(item.playlist.id.value)
    }

    // AC-12 / AC-13: loading gate and timeout

    /** AC-12: while auth is Loading nothing is requested; Loaded(guest) loads public Live/Music only. */
    @Test
    fun ac12LoadingGateThenGuest() = runTest {
        auth.loadState.value = AuthLoadState.Loading
        val vm = viewModel()
        advanceTimeBy(2.seconds)
        runCurrent()
        assertTrue(vm.state.value.accountLoading)
        assertEquals(emptyList(), source.trendingCalls)
        assertEquals(emptyList(), youtube.calls)

        auth.finishLoading(accounts = emptyList(), active = null)
        advanceUntilIdle()
        assertFalse(vm.state.value.accountLoading)
        assertEquals(listOf("Live:first", "Music:first"), source.trendingCalls)
        assertEquals(emptyList(), youtube.calls)
        assertNull(vm.state.value.personal)
    }

    /** AC-12: Loading → Loaded(A) calls homeFeed(ForYou) only, never the public source. */
    @Test
    fun ac12LoadingGateThenAccount() = runTest {
        auth.loadState.value = AuthLoadState.Loading
        youtube.homeFeedResults = mapOf(HomeTopic.ForYou to feed(shelf("Recommended", 1..3, "a")))
        val vm = viewModel()
        runCurrent()
        assertEquals(emptyList(), youtube.calls)

        auth.finishLoading(accounts = listOf(accountA), active = accountA)
        advanceUntilIdle()
        assertEquals(listOf("homeFeed(ForYou)"), youtube.calls)
        assertEquals(emptyList(), source.trendingCalls)
        assertEquals(listOf("Recommended"), vm.titles())
    }

    /** AC-13: Loading beyond the timeout → public Home; Loaded(A) later → personal feed, no notice. */
    @Test
    fun ac13TimeoutShowsPublicThenPersonal() = runTest {
        auth.loadState.value = AuthLoadState.Loading
        youtube.homeFeedResults = mapOf(HomeTopic.ForYou to feed(shelf("Recommended", 1..3, "a")))
        val vm = viewModel()
        advanceTimeBy(HomeViewModel.AccountLoadTimeout - 1.milliseconds)
        runCurrent()
        assertTrue(vm.state.value.accountLoading)
        advanceTimeBy(2.milliseconds)
        runCurrent()
        assertFalse(vm.state.value.accountLoading)
        assertNull(vm.state.value.personal)
        advanceUntilIdle()
        assertEquals(listOf("Live:first", "Music:first"), source.trendingCalls)
        assertEquals(emptyList(), youtube.calls)

        auth.finishLoading(accounts = listOf(accountA), active = accountA)
        advanceUntilIdle()
        assertEquals(listOf("Recommended"), vm.titles())
        assertNull(vm.state.value.notice)
    }

    /** AC-13: a throwing auth resolver → public Home; the log entry contains only the exception type. */
    @Test
    fun ac13ThrowingAuthResolverIsGuest() = runTest {
        val vm = viewModel(repository = { error("keyring $EmailA") })
        advanceUntilIdle()
        assertFalse(vm.state.value.accountLoading)
        assertNull(vm.state.value.personal)
        assertEquals(listOf("Live:first", "Music:first"), source.trendingCalls)
        val entry = logs.entries.single { "auth" in it.message }
        assertEquals("auth unavailable: IllegalStateException", entry.message)
        assertNull(entry.throwable)
    }

    /** AC-13: a throwing AuthenticatedYouTube resolver → public Home (as guest), logged by type only. */
    @Test
    fun ac13ThrowingYouTubeResolverIsGuest() = runTest {
        val vm = viewModel(authenticated = { error("innertube $EmailA") })
        advanceUntilIdle()
        assertNull(vm.state.value.personal)
        assertNull(vm.state.value.notice)
        assertEquals(listOf("Live:first", "Music:first"), source.trendingCalls)
        assertTrue(logs.entries.any { it.message == "youtube unavailable: IllegalStateException" })
    }

    /** AC-13 / §3.4: StorageUnavailable behaves as guest. */
    @Test
    fun ac13StorageUnavailableIsGuest() = runTest {
        auth.loadState.value = AuthLoadState.Loading
        val vm = viewModel()
        auth.finishLoading(state = AuthLoadState.StorageUnavailable)
        advanceUntilIdle()
        assertNull(vm.state.value.personal)
        assertEquals(emptyList(), youtube.calls)
        assertEquals(listOf("Live:first", "Music:first"), source.trendingCalls)
    }

    // AC-15 / AC-16: rows and paging

    /**
     * AC-15: server order; untitled sections without next merge into the previous row (de-duplicated), also across a
     * vertical page; a leading untitled section is its own untitled row; empty rows are dropped; progress is kept.
     */
    @Test
    fun ac15SectionsMapToRows() = runTest {
        val withProgress = FeedSection("Continue", listOf(entry(1, "p", progress = 0.4f)), null)
        youtube.homeFeedResults = mapOf(
            HomeTopic.ForYou to feed(
                shelf(null, 1..2, "u"),
                shelf("Recommended", 1..3, "r", next = "row-next"),
                shelf(null, 3..5, "r"),
                shelf("Empty", IntRange.EMPTY, "e"),
                withProgress,
                shelf("Mixes", 1..2, "m"),
                next = "page-2",
            ),
        )
        youtube.homeFeedPageResult = { feed(shelf(null, 2..4, "m"), shelf("Untitled with next", 1..1, "n")) }
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(listOf(null, "Recommended", "Continue", "Mixes"), vm.titles())
        val rows = vm.personal.rows
        assertEquals(ids(1..2, "u"), rows[0].ids())
        assertEquals(ids(1..5, "r"), rows[1].ids())
        assertEquals(WatchProgress(0.4f), rows[2].items.items.single().progress)
        assertEquals(ids(1..2, "m"), rows[3].ids())
        val generation = rows[0].key.substringBefore(':')
        assertEquals((0..3).map { "$generation:$it" }, rows.map { it.key })
        assertTrue(generation.startsWith("g"))

        vm.loadMoreRows()
        advanceUntilIdle()
        assertEquals(listOf(null, "Recommended", "Continue", "Mixes", "Untitled with next"), vm.titles())
        assertEquals(ids(1..4, "m"), vm.personal.rows[3].ids())
        assertTrue(vm.personal.endReached)
    }

    /** AC-16: the end of a row calls sectionItems once; a failing row has its own error and Retry. */
    @Test
    fun ac16RowPagingIsPerRow() = runTest {
        youtube.homeFeedResults = mapOf(
            HomeTopic.ForYou to feed(shelf("A", 1..3, "a", next = "a-next"), shelf("B", 1..3, "b", next = "b-next")),
        )
        youtube.sectionItemsResult = AppResult.Failure(AppError.Network("offline"))
        val vm = viewModel()
        advanceUntilIdle()
        val (a, b) = vm.personal.rows.map { it.key }
        vm.loadMoreInRow(a)
        vm.loadMoreInRow(a)
        advanceUntilIdle()
        assertEquals(1, youtube.calls.count { it == "sectionItems()" })
        assertEquals(AppError.Network("offline"), vm.personal.rows[0].items.error)
        assertNull(vm.personal.rows[1].items.error)
        assertEquals(ids(1..3, "b"), vm.personal.rows[1].ids())

        youtube.sectionItemsResult = AppResult.Success(Page(listOf(entry(4, "a"), entry(1, "a")), null))
        vm.retryRow(a)
        advanceUntilIdle()
        assertEquals(ids(1..4, "a"), vm.personal.rows[0].ids())
        assertTrue(vm.personal.rows[0].items.endReached)
        assertFalse(vm.personal.rows[1].items.endReached)
        vm.loadMoreInRow(b)
        advanceUntilIdle()
        assertEquals(3, youtube.calls.count { it == "sectionItems()" })
    }

    /** AC-16: loadMoreRows calls homeFeedPage once; a failure keeps the rows and sets rowsError; retryRows repeats. */
    @Test
    fun ac16VerticalPaging() = runTest {
        youtube.homeFeedResults = mapOf(HomeTopic.ForYou to feed(shelf("A", 1..3, "a"), next = "page-2"))
        youtube.homeFeedPageResult = { failure(AppError.Http(503, "unavailable")) }
        val gate = CompletableDeferred<Unit>()
        val vm = viewModel()
        advanceUntilIdle()
        youtube.homeFeedGate = gate
        vm.loadMoreRows()
        runCurrent()
        assertTrue(vm.personal.rowsLoading)
        vm.loadMoreRows()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, youtube.calls.count { it == "homeFeedPage()" })
        assertEquals(AppError.Http(503, "unavailable"), vm.personal.rowsError)
        assertEquals(listOf("A"), vm.titles())
        vm.loadMoreRows()
        advanceUntilIdle()
        assertEquals(1, youtube.calls.count { it == "homeFeedPage()" })

        youtube.homeFeedPageResult = { feed(shelf("B", 1..2, "b")) }
        vm.retryRows()
        advanceUntilIdle()
        assertEquals(2, youtube.calls.count { it == "homeFeedPage()" })
        assertNull(vm.personal.rowsError)
        assertEquals(listOf("A", "B"), vm.titles())
        assertTrue(vm.personal.endReached)
    }

    // AC-17 / AC-18 / AC-20: identity changes

    /** AC-17: A's call released after the switch to B never shows A's rows; B's feed is shown in a new generation. */
    @Test
    fun ac17SwitchDuringLoadNeverShowsThePreviousAccount() = runTest {
        val bound = AccountBoundYouTube(auth)
        val aFeed = feed(shelf("A shelf", 1..3, "a"), chips = listOf(chip("A chip")))
        bound.results[accountA.id] = aFeed
        bound.results[accountB.id] = feed(shelf("B shelf", 1..3, "b"))
        bound.gates[accountA.id] = CompletableDeferred()
        bound.gates[accountB.id] = CompletableDeferred()
        val vm = viewModel(authenticated = { bound })
        val seen = record(vm)
        advanceUntilIdle()
        assertEquals(listOf("homeFeed(ForYou) as a"), bound.calls)
        val loadingKeys = vm.personal.rows.map { it.key }

        auth.switchTo(accountB.id)
        runCurrent()
        val afterSwitch = seen.size
        bound.gates.getValue(accountA.id).complete(Unit)
        advanceUntilIdle()
        bound.gates.getValue(accountB.id).complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("homeFeed(ForYou) as a", "homeFeed(ForYou) as b"), bound.calls)
        assertEquals(listOf("B shelf"), vm.titles())
        val forbidden = (aFeed as AppResult.Success).value.fixtureStrings().toSet()
        seen.drop(afterSwitch - 1).forEach { state ->
            assertTrue(state.personalStrings().none { it in forbidden }, "A's data after the switch: $state")
        }
        assertTrue(vm.personal.rows.all { it.key !in loadingKeys })
        assertTrue(vm.personal.rows.single().key.startsWith("g"))
    }

    /**
     * AC-18: sign-out clears personal state in the same emission as activeAccount = null, then the public Home;
     * nothing calls AuthenticatedYouTube afterwards. Signing in again loads that account with the chip reset to ForYou.
     */
    @Test
    fun ac18SignOutClearsAndSignInAgainResetsTheChip() = runTest {
        youtube.homeFeedResults = mapOf(
            HomeTopic.ForYou to feed(shelf("Recommended", 1..3, "a", next = "row")),
            HomeTopic.Music to feed(shelf("Music shelf", 1..3, "mu", next = "row"), next = "page"),
        )
        val vm = viewModel()
        advanceUntilIdle()
        vm.selectChip(HomeChipUi.Topic(HomeTopic.Music))
        advanceUntilIdle()
        assertEquals(HomeChipUi.Topic(HomeTopic.Music), vm.personal.selected)
        val rowKey = vm.personal.rows.single().key
        val seen = record(vm)
        val calls = youtube.calls.size

        auth.signOut(accountA.id)
        runCurrent()
        assertNull(vm.state.value.personal)
        assertTrue(seen.last().personal == null)
        vm.loadMoreRows()
        vm.loadMoreInRow(rowKey)
        vm.selectChip(HomeChipUi.Topic(HomeTopic.Gaming))
        advanceUntilIdle()
        assertEquals(calls, youtube.calls.size)
        assertEquals(listOf(Live, Music), vm.state.value.sections.take(2).map { it.category })
        assertTrue(source.trendingCalls.containsAll(listOf("Live:first", "Music:first")))
        assertTrue(seen.drop(1).all { it.personal == null && it.notice == null })

        auth.accounts.value = auth.accounts.value + AuthAccount(accountA, AccountStatus.SignedIn)
        auth.activeAccount.value = accountA
        advanceUntilIdle()
        assertEquals(HomeChipUi.ForYou, vm.personal.selected)
        assertEquals(listOf("Recommended"), vm.titles())
        assertTrue(vm.personal.rows.single().key != rowKey)
    }

    /** AC-20: AuthRequired(NotSignedIn) caused by a switch is not a notice; the new identity's feed loads. */
    @Test
    fun ac20NotSignedInCausedByASwitchIsNoNotice() = runTest {
        val switching = object : AuthenticatedYouTube by youtube {
            var first = true

            override suspend fun homeFeed(topic: HomeTopic): AppResult<HomeFeed> {
                if (first) {
                    first = false
                    // The account changes while the request runs; the VM sees the result before the change.
                    auth.activeAccount.value = accountB
                    return failure(AppError.AuthRequired(AuthRequiredReason.NotSignedIn, "switched"))
                }
                return feed(shelf("B shelf", 1..2, "b"))
            }
        }
        val vm = viewModel(authenticated = { switching })
        val seen = record(vm)
        advanceUntilIdle()
        assertTrue(seen.all { it.notice == null })
        assertEquals(listOf("B shelf"), vm.titles())
    }

    // AC-19: fallback

    /** AC-19: every For-you first-page failure falls back to the public Home with the matching notice. */
    @Test
    fun ac19FirstPageFailuresFallBackWithANotice() = runTest {
        val cases = listOf(
            failure(AppError.AuthRequired(AuthRequiredReason.ReauthRequired, "401")) to HomeNotice.SignInAgain,
            failure(AppError.Http(400, "bad request")) to HomeNotice.PersonalUnavailable,
            failure(AppError.Parsing("shape")) to HomeNotice.PersonalUnavailable,
            failure(AppError.Network("offline")) to HomeNotice.PersonalUnavailable,
            failure(AppError.Unavailable(UnavailableReason.BotCheck, "bot")) to HomeNotice.PersonalUnavailable,
            failure(AppError.AuthRequired(AuthRequiredReason.SecureStorageUnavailable, "s")) to
                HomeNotice.PersonalUnavailable,
            failure(AppError.AuthRequired(AuthRequiredReason.NotSignedIn, "same account")) to
                HomeNotice.PersonalUnavailable,
            feed() to HomeNotice.PersonalEmpty,
            feed(shelf("Empty", IntRange.EMPTY, "e")) to HomeNotice.PersonalEmpty,
        )
        cases.forEach { (result, notice) ->
            youtube.homeFeedResults = mapOf(HomeTopic.ForYou to result)
            val vm = viewModel()
            advanceUntilIdle()
            val state = vm.state.value
            assertEquals(notice, state.notice, "$result")
            assertNull(state.personal)
            assertTrue(state.sections.isNotEmpty())
            assertEquals(3, state.sections.first().items.items.size)
        }
    }

    /** AC-19: retryPersonal clears the notice, keeps the public sections while it loads, and re-requests ForYou. */
    @Test
    fun ac19RetryPersonal() = runTest {
        youtube.homeFeedResults = mapOf(HomeTopic.ForYou to failure(AppError.Network("offline")))
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(HomeNotice.PersonalUnavailable, vm.state.value.notice)

        youtube.homeFeedResults = mapOf(HomeTopic.ForYou to feed(shelf("Recommended", 1..2, "a")))
        val gate = CompletableDeferred<Unit>()
        youtube.homeFeedGate = gate
        vm.retryPersonal()
        advanceUntilIdle()
        assertNull(vm.state.value.notice)
        assertNull(vm.state.value.personal)
        assertTrue(vm.state.value.sections.isNotEmpty())
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("homeFeed(ForYou)", "homeFeed(ForYou)"), youtube.calls)
        assertEquals(listOf("Recommended"), vm.titles())
    }

    // AC-21: chips

    /**
     * AC-21: [ForYou] + server chips (deduped, max 10) + topics; a server chip calls homeFeedPage(chip.page), a topic
     * homeFeed(topic); reselecting the selected chip does nothing.
     */
    @Test
    fun ac21ChipsAndSelection() = runTest {
        val server = listOf(chip("Live"), chip("live")) + (1..11).map { chip("Chip $it") }
        youtube.homeFeedResults = mapOf(
            HomeTopic.ForYou to feed(shelf("Recommended", 1..2, "a"), chips = server),
            HomeTopic.News to feed(shelf("News shelf", 1..2, "n")),
        )
        val tokens = mutableListOf<PageToken>()
        youtube.homeFeedPageResult = { token ->
            tokens += token
            feed(shelf("Chip shelf", 1..2, "c"))
        }
        val vm = viewModel()
        advanceUntilIdle()
        val chips = vm.personal.chips
        assertEquals(HomeChipUi.ForYou, chips.first())
        val serverChips = chips.filterIsInstance<HomeChipUi.Server>().map { it.chip.title }
        assertEquals(listOf("Live") + (1..9).map { "Chip $it" }, serverChips)
        assertEquals(HomeViewModel.DefaultTopics.map { HomeChipUi.Topic(it) }, chips.takeLast(4))
        assertEquals(15, chips.size)

        vm.selectChip(HomeChipUi.ForYou)
        advanceUntilIdle()
        assertEquals(listOf("homeFeed(ForYou)"), youtube.calls)

        vm.selectChip(chips[2])
        advanceUntilIdle()
        assertEquals(listOf(server[2].page), tokens)
        assertEquals(listOf("Chip shelf"), vm.titles())
        assertEquals(chips, vm.personal.chips)

        vm.selectChip(HomeChipUi.Topic(HomeTopic.News))
        advanceUntilIdle()
        assertEquals("homeFeed(News)", youtube.calls.last())
        assertEquals(listOf("News shelf"), vm.titles())
    }

    /** AC-21: a failing chip shows an error with Retry in the content (no public fallback). */
    @Test
    fun ac21FailingChipShowsInlineError() = runTest {
        youtube.homeFeedResults = mapOf(
            HomeTopic.ForYou to feed(shelf("Recommended", 1..2, "a"), chips = listOf(chip("Server"))),
            HomeTopic.Sports to failure(AppError.Network("offline")),
        )
        youtube.homeFeedPageResult = { failure(AppError.Http(500, "server")) }
        val vm = viewModel()
        advanceUntilIdle()
        vm.selectChip(vm.personal.chips[1])
        advanceUntilIdle()
        assertEquals(AppError.Http(500, "server"), vm.personal.rowsError)
        assertTrue(vm.personal.rows.isEmpty())
        assertNull(vm.state.value.notice)
        assertEquals(emptyList(), source.trendingCalls)

        youtube.homeFeedPageResult = { feed(shelf("Server shelf", 1..2, "s")) }
        vm.retryRows()
        advanceUntilIdle()
        assertEquals(listOf("Server shelf"), vm.titles())

        vm.selectChip(HomeChipUi.Topic(HomeTopic.Sports))
        advanceUntilIdle()
        assertEquals(AppError.Network("offline"), vm.personal.rowsError)
        assertTrue(HomeChipUi.Topic(HomeTopic.Sports) in vm.personal.chips)
        assertEquals(emptyList(), source.trendingCalls)
    }

    /**
     * AC-21: an empty, unparsable or non-retryable topic is hidden and selection returns to ForYou; refresh on ForYou
     * re-checks hidden topics.
     */
    @Test
    fun ac21BrokenTopicsAreHiddenAndRechecked() = runTest {
        youtube.homeFeedResults = mapOf(
            HomeTopic.ForYou to feed(shelf("Recommended", 1..2, "a")),
            HomeTopic.Music to feed(),
            HomeTopic.Gaming to failure(AppError.Parsing("shape")),
            HomeTopic.News to failure(AppError.Unavailable(UnavailableReason.GeoRestricted, "geo")),
        )
        val vm = viewModel()
        advanceUntilIdle()
        listOf(HomeTopic.Music, HomeTopic.Gaming, HomeTopic.News).forEach { topic ->
            vm.selectChip(HomeChipUi.Topic(topic))
            advanceUntilIdle()
            assertEquals(HomeChipUi.ForYou, vm.personal.selected)
            assertTrue(HomeChipUi.Topic(topic) !in vm.personal.chips)
            assertEquals(listOf("Recommended"), vm.titles())
        }
        assertEquals(listOf(HomeChipUi.ForYou, HomeChipUi.Topic(HomeTopic.Sports)), vm.personal.chips)

        youtube.homeFeedResults = youtube.homeFeedResults + (HomeTopic.Music to feed(shelf("Music", 1..2, "mu")))
        vm.refresh()
        advanceUntilIdle()
        assertEquals(2, youtube.calls.count { it == "homeFeed(Music)" })
        assertEquals(
            listOf(HomeChipUi.ForYou, HomeChipUi.Topic(HomeTopic.Music), HomeChipUi.Topic(HomeTopic.Sports)),
            vm.personal.chips,
        )
    }

    // AC-26 / AC-27

    /** AC-26: no log entry or toString() contains fixture titles, chip titles, IDs, tokens or account data. */
    @Test
    fun ac26LogsAndToStringContainNoPersonalData() = runTest {
        val home = feed(
            shelf("Secret shelf title", 1..3, "s", next = "$SecretToken-row"),
            FeedSection(
                "Channels",
                listOf(
                    FeedEntry(ContentItem.ChannelItem(fixtureChannel, null, null)),
                    FeedEntry(ContentItem.PlaylistItem(fixturePlaylist)),
                ),
                null,
            ),
            chips = listOf(chip("Secret chip")),
            next = "$SecretToken-page",
        )
        youtube.homeFeedResults = mapOf(
            HomeTopic.ForYou to home,
            HomeTopic.Music to failure(AppError.Parsing("Secret shelf title")),
        )
        youtube.sectionItemsResult = AppResult.Failure(AppError.Network("offline $SecretToken"))
        youtube.homeFeedPageResult = { failure(AppError.Http(400, "bad $SecretToken")) }
        val vm = viewModel()
        advanceUntilIdle()
        vm.loadMoreInRow(vm.personal.rows.first().key)
        vm.loadMoreRows()
        advanceUntilIdle()
        vm.selectChip(HomeChipUi.Topic(HomeTopic.Music))
        advanceUntilIdle()
        val rendered = vm.state.value.toString()
        auth.signOut(accountA.id)
        advanceUntilIdle()

        val forbidden = (home as AppResult.Success).value.fixtureStrings() +
            listOf(SecretToken, accountA.id, accountA.displayName, EmailA)
        val texts = logs.entries.map { it.message } + rendered + vm.state.value.toString()
        assertTrue(logs.entries.isNotEmpty())
        forbidden.forEach { secret -> texts.forEach { assertFalse(secret in it, "'$secret' leaked: $it") } }
    }

    /** AC-27: the personal feed lives only in the VM: a new HomeViewModel starts without it and requests it again. */
    @Test
    fun ac27PersonalFeedIsNotRestored() = runTest {
        youtube.homeFeedResults = mapOf(HomeTopic.ForYou to feed(shelf("Recommended", 1..2, "a")))
        viewModel()
        advanceUntilIdle()
        val second = viewModel()
        assertTrue(second.state.value.accountLoading)
        assertNull(second.state.value.personal)
        advanceUntilIdle()
        assertEquals(listOf("homeFeed(ForYou)", "homeFeed(ForYou)"), youtube.calls)
    }
}
