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
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.LogSink
import tv.telvy.core.model.Video
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.FeedSection
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.TrendingCategory.Gaming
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
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** tv-home-hero: featured-item rules of [HomeViewModel] (AC-1…AC-6, AC-22). */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions") // One test per acceptance-criterion aspect.
class HomeHeroViewModelTest {
    private val source = TrendingSource()
    private val auth = TestAuthRepository(accounts = listOf(accountA, accountB), active = accountA)
    private val guest = TestAuthRepository()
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
        repository: AuthRepository = guest,
        authenticated: AuthenticatedYouTube = youtube,
    ): HomeViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return HomeViewModel(source, auth = { repository }, youtube = { authenticated }, fallbackQuery = { null })
    }

    private fun TestScope.record(vm: HomeViewModel): List<HomeUiState> {
        val seen = mutableListOf<HomeUiState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { seen += it } }
        return seen
    }

    private val HomeViewModel.hero: HeroItem? get() = state.value.hero

    private fun videos(vararg items: Video, next: String? = null): AppResult<Page<Video>> =
        AppResult.Success(Page(items.toList(), next?.let(::PageToken)))

    // AC-1: guest

    /** AC-1: the first non-live video of the first settled section; null while the deciding sections load. */
    @Test
    fun ac1GuestFirstNonLiveVideo() = runTest {
        val gate = CompletableDeferred<Unit>()
        source.gates[Live] = gate
        source.first[Live] = videos(live(1), vod(1), live(2))
        source.first[Music] = videos(vod(1, "m"))
        val vm = viewModel()
        advanceUntilIdle()
        assertNull(vm.hero, "Live still loading")
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(HeroItem(vod(1), HeroKind.Trending), vm.hero)
    }

    /** AC-1: an all-live Live chart defers to Music's first VOD, even when Music answers first. */
    @Test
    fun ac1AllLiveChartDefersToMusicInCategoryOrder() = runTest {
        val gate = CompletableDeferred<Unit>()
        source.gates[Live] = gate
        source.first[Live] = videos(live(1), live(2))
        source.first[Music] = videos(vod(1, "m"), vod(2, "m"))
        val vm = viewModel()
        advanceUntilIdle()
        assertTrue(vm.state.value.sections.single { it.category == Music }.items.items.isNotEmpty())
        assertNull(vm.hero, "Music answered first: waits for Live")
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(HeroItem(vod(1, "m"), HeroKind.Trending), vm.hero)
    }

    /** AC-1: only live videos loaded (Music hidden or failed) → the first live video; a lazy Gaming is not awaited. */
    @Test
    fun ac1LiveFallbackWhenMusicHiddenOrFailed() = runTest {
        listOf(videos(), AppResult.Failure(AppError.Network("offline"))).forEach { music ->
            source.first[Live] = videos(live(1), live(2))
            source.first[Music] = music
            val vm = viewModel()
            advanceUntilIdle()
            assertEquals(HeroItem(live(1), HeroKind.Trending), vm.hero, "$music")
            assertFalse(source.trendingCalls.any { it.startsWith("Gaming") })
        }
    }

    /** AC-1 / AC-2: a later VOD (lazy Gaming) keeps the live fallback; refresh() picks the first non-live video. */
    @Test
    fun ac1LiveFallbackIsNotUpgradedUntilRefresh() = runTest {
        source.first[Live] = videos(live(1))
        source.first[Music] = videos()
        source.first[Gaming] = videos(vod(1, "g"))
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(live(1), vm.hero?.video)
        vm.loadMore(Gaming)
        advanceUntilIdle()
        assertEquals(live(1), vm.hero?.video)
        vm.refresh()
        advanceUntilIdle()
        assertEquals(HeroItem(vod(1, "g"), HeroKind.Trending), vm.hero)
    }

    /** AC-1: Live hidden and Music = [M1] → M1; no video anywhere → null; while accountLoading → null. */
    @Test
    fun ac1LiveHiddenNoVideosAndAccountLoading() = runTest {
        source.first[Live] = videos()
        source.first[Music] = videos(vod(1, "m"))
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(vod(1, "m"), vm.hero?.video)

        source.first[Music] = videos()
        val empty = viewModel()
        advanceUntilIdle()
        assertNull(empty.hero)

        val loading = TestAuthRepository(loadState = AuthLoadState.Loading)
        val waiting = viewModel(repository = loading)
        advanceTimeBy(HomeViewModel.AccountLoadTimeout - 1.milliseconds)
        runCurrent()
        assertTrue(waiting.state.value.accountLoading)
        assertNull(waiting.hero)
    }

    // AC-2: stability

    /** AC-2: paging, retry and failures of other sections never change the hero; refresh() recomputes it. */
    @Test
    fun ac2HeroIsStableUntilRefresh() = runTest {
        source.first[Live] = videos(vod(1, "l"), vod(2, "l"), next = "more")
        source.more[Live] = videos(vod(3, "l"))
        source.first[Music] = AppResult.Failure(AppError.Network("offline"))
        val vm = viewModel()
        val seen = record(vm)
        advanceUntilIdle()
        val hero = assertNotNull(vm.hero)
        assertEquals(vod(1, "l"), hero.video)

        source.first[Music] = videos(vod(1, "m"))
        vm.retry(Music)
        vm.loadMore(Live)
        source.first[Gaming] = AppResult.Failure(AppError.Network("offline"))
        vm.loadMore(Gaming)
        advanceUntilIdle()
        assertTrue(seen.mapNotNull { it.hero }.all { it == hero }, "no emission with a different hero")

        source.first[Live] = videos(vod(9, "l"))
        vm.refresh()
        advanceUntilIdle()
        assertEquals(vod(9, "l"), vm.hero?.video)
    }

    // AC-3: personal

    /** AC-3: the first non-live resumable entry → ContinueWatching with its progress. */
    @Test
    fun ac3ContinueWatchingUsesLibraryThresholds() = runTest {
        val target = vod(7, "a")
        youtube.homeFeedResults = mapOf(HomeTopic.ForYou to personalFeed(withResumable = true))
        val vm = viewModel(repository = auth)
        advanceUntilIdle()
        assertEquals(HeroItem(target, HeroKind.ContinueWatching, WatchProgress(0.4f)), vm.hero)
    }

    /** AC-3: without a resumable entry the first video, live included (ForYou); only channels/playlists → null. */
    @Test
    fun ac3WithoutResumableTheFirstVideo() = runTest {
        youtube.homeFeedResults = mapOf(HomeTopic.ForYou to personalFeed(withResumable = false))
        val vm = viewModel(repository = auth)
        advanceUntilIdle()
        assertEquals(HeroItem(live(2, "a"), HeroKind.ForYou), vm.hero)

        youtube.homeFeedResults = mapOf(
            HomeTopic.ForYou to feed(FeedSection("Live", listOf(liveEntry(5), liveEntry(6)), null)),
        )
        val allLive = viewModel(repository = auth)
        advanceUntilIdle()
        assertEquals(HeroItem(live(5, "a"), HeroKind.ForYou), allLive.hero)

        youtube.homeFeedResults = mapOf(
            HomeTopic.ForYou to feed(
                FeedSection(
                    "Mixed",
                    listOf(FeedEntry(channelItem), FeedEntry(ContentItem.PlaylistItem(fixturePlaylist))),
                    null,
                ),
            ),
        )
        val noVideo = viewModel(repository = auth)
        advanceUntilIdle()
        assertNotNull(noVideo.state.value.personal)
        assertNull(noVideo.hero)
    }

    /** The §3.2 resume rule on its boundaries (library §7 decision 7). */
    @Test
    fun ac3ResumableBoundaries() {
        val v = vod(1)
        assertTrue(isResumable(v, WatchProgress(0.5f, position = 10.seconds)))
        assertTrue(isResumable(v, WatchProgress(0.5f, position = 580.seconds)))
        assertFalse(isResumable(v, WatchProgress(0.5f, position = 9.seconds)))
        assertFalse(isResumable(v, WatchProgress(0.5f, position = 581.seconds)))
        assertFalse(isResumable(v, WatchProgress(0.95f)))
        assertFalse(isResumable(v.copy(duration = null), WatchProgress(0.5f)))
        assertFalse(isResumable(v, null))
    }

    // AC-4: no extra request

    /** AC-4: the hero causes no call of its own (guest and personal). */
    @Test
    fun ac4NoExtraRequest() = runTest {
        source.first[Live] = videos(live(1), vod(1))
        source.first[Music] = videos(vod(1, "m"))
        viewModel()
        advanceUntilIdle()
        assertEquals(listOf("Live:first", "Music:first"), source.trendingCalls)
        assertEquals(emptyList(), youtube.calls)

        youtube.homeFeedResults = mapOf(HomeTopic.ForYou to personalFeed(withResumable = true))
        val vm = viewModel(repository = auth)
        advanceUntilIdle()
        assertNotNull(vm.hero)
        assertEquals(listOf("homeFeed(ForYou)"), youtube.calls)
        assertEquals(listOf("Live:first", "Music:first"), source.trendingCalls)
    }

    // AC-5: chips and fallback

    /** AC-5: a topic gives Chip, For you again ForYou; a For-you failure falls back to Trending. */
    @Test
    fun ac5ChipsAndFallback() = runTest {
        youtube.homeFeedResults = mapOf(
            HomeTopic.ForYou to feed(shelf("Recommended", 1..3, "a")),
            HomeTopic.Music to feed(shelf("Music", 1..3, "mu")),
        )
        val vm = viewModel(repository = auth)
        advanceUntilIdle()
        assertEquals(HeroItem(video(1, "a"), HeroKind.ForYou), vm.hero)
        val gate = CompletableDeferred<Unit>()
        youtube.homeFeedGate = gate
        vm.selectChip(HomeChipUi.Topic(HomeTopic.Music))
        advanceUntilIdle()
        assertNull(vm.hero, "the previous feed's hero is dropped with its content")
        gate.complete(Unit)
        youtube.homeFeedGate = null
        advanceUntilIdle()
        assertEquals(HeroItem(video(1, "mu"), HeroKind.Chip), vm.hero)
        vm.selectChip(HomeChipUi.ForYou)
        advanceUntilIdle()
        assertEquals(HeroKind.ForYou, vm.hero?.kind)

        source.first[Live] = videos(vod(1, "l"))
        youtube.homeFeedResults = mapOf(HomeTopic.ForYou to failure(AppError.Network("offline")))
        val fallback = viewModel(repository = auth)
        advanceUntilIdle()
        assertEquals(HomeNotice.PersonalUnavailable, fallback.state.value.notice)
        assertEquals(HeroItem(vod(1, "l"), HeroKind.Trending), fallback.hero)
    }

    /** AC-5: timeout → public (Trending) → Loaded(A) replaces it with the personal hero. */
    @Test
    fun ac5TimeoutThenPersonalReplacesTrending() = runTest {
        source.first[Live] = videos(vod(1, "l"))
        auth.loadState.value = AuthLoadState.Loading
        youtube.homeFeedResults = mapOf(HomeTopic.ForYou to feed(shelf("Recommended", 1..3, "a")))
        val vm = viewModel(repository = auth)
        advanceTimeBy(HomeViewModel.AccountLoadTimeout + 1.milliseconds)
        advanceUntilIdle()
        assertEquals(HeroKind.Trending, vm.hero?.kind)
        auth.finishLoading(accounts = listOf(accountA), active = accountA)
        advanceUntilIdle()
        assertEquals(HeroItem(video(1, "a"), HeroKind.ForYou), vm.hero)
    }

    // AC-6: identity

    /** AC-6: switch A → B with A's call released late: hero null with personal, never A's video afterwards. */
    @Test
    fun ac6SwitchNeverShowsThePreviousIdentitysHero() = runTest {
        val bound = AccountBoundYouTube(auth)
        bound.results[accountA.id] = feed(shelf("A shelf", 1..3, "a"))
        bound.results[accountB.id] = feed(shelf("B shelf", 1..3, "b"))
        val vm = viewModel(authenticated = bound, repository = auth)
        advanceUntilIdle()
        assertEquals(video(1, "a"), vm.hero?.video)
        val seen = record(vm)

        bound.gates[accountA.id] = CompletableDeferred()
        bound.gates[accountB.id] = CompletableDeferred()
        auth.switchTo(accountB.id)
        runCurrent()
        val cleared = seen.first { it.personal?.rows.isNullOrEmpty() }
        assertNull(cleared.hero)
        bound.gates.getValue(accountA.id).complete(Unit)
        bound.gates.getValue(accountB.id).complete(Unit)
        advanceUntilIdle()
        assertEquals(video(1, "b"), vm.hero?.video)
        val afterSwitch = seen.drop(seen.indexOf(cleared))
        assertTrue(afterSwitch.none { it.hero?.video?.id == video(1, "a").id })
    }

    /** AC-6: sign-out clears the hero in the same emission as personal; toString() shows only the kind. */
    @Test
    fun ac6SignOutAndToString() = runTest {
        youtube.homeFeedResults = mapOf(HomeTopic.ForYou to personalFeed(withResumable = true))
        val vm = viewModel(repository = auth)
        advanceUntilIdle()
        val hero = assertNotNull(vm.hero)
        val text = vm.state.value.toString()
        assertTrue("hero=ContinueWatching" in text, text)
        fixtureStrings(hero.video).forEach { assertFalse(it in text, it) }
        assertEquals("HeroItem(kind=ContinueWatching)", hero.toString())

        val seen = record(vm)
        auth.signOut(accountA.id)
        runCurrent()
        val cleared = seen.first { it.personal == null }
        assertNull(cleared.hero)
        assertTrue(seen.drop(seen.indexOf(cleared)).none { it.hero?.video == hero.video })
    }

    // AC-22: logs

    /** AC-22: no log entry contains a fixture title, video ID, channel name or thumbnail URL. */
    @Test
    fun ac22LogsContainNoFixtureData() = runTest {
        source.first[Live] = videos(vod(1, "l"))
        source.first[Music] = AppResult.Failure(AppError.Network("offline"))
        youtube.homeFeedResults = mapOf(HomeTopic.ForYou to failure(AppError.Parsing("shape")))
        val vm = viewModel(repository = auth)
        advanceUntilIdle()
        assertNotNull(vm.hero)
        Log.i("Test") { vm.state.value.toString() }
        val forbidden = fixtureStrings(vod(1, "l")) + fixtureStrings(vod(7, "a"))
        logs.entries.forEach { entry -> forbidden.forEach { assertFalse(it in entry.message, entry.message) } }
        assertTrue(logs.entries.isNotEmpty())
    }

    /**
     * Rows of AC-3 (all 600 s): a channel, a live video with progress, 0.97, 0.4 at 5 s, 590 s, unknown duration,
     * 0.4 without position (the resumable one, [withResumable]).
     */
    private fun personalFeed(withResumable: Boolean) = feed(
        FeedSection(
            "First",
            listOf(
                FeedEntry(channelItem),
                FeedEntry(ContentItem.VideoItem(live(2, "a")), WatchProgress(0.5f)),
                FeedEntry(ContentItem.VideoItem(vod(3, "a")), WatchProgress(0.97f)),
            ),
            null,
        ),
        FeedSection(
            "Second",
            listOfNotNull(
                FeedEntry(ContentItem.VideoItem(vod(4, "a")), WatchProgress(0.4f, position = 5.seconds)),
                FeedEntry(ContentItem.VideoItem(vod(5, "a")), WatchProgress(0.98f, position = 590.seconds)),
                FeedEntry(ContentItem.VideoItem(vod(6, "a").copy(duration = null)), WatchProgress(0.5f)),
                if (withResumable) FeedEntry(ContentItem.VideoItem(vod(7, "a")), WatchProgress(0.4f)) else null,
            ),
            null,
        ),
    )

    private fun liveEntry(n: Int) = FeedEntry(ContentItem.VideoItem(live(n, "a")))

    private val channelItem = ContentItem.ChannelItem(fixtureChannel, description = null, videoCount = null)

    private fun fixtureStrings(v: Video) =
        listOf(v.title, v.id.value, v.channel.name, v.channel.id?.value.orEmpty()) + v.thumbnails.map { it.url }
}

private val Length: Duration = 600.seconds

internal fun vod(n: Int, prefix: String = "v"): Video = video(n, prefix).copy(duration = Length)

internal fun live(n: Int, prefix: String = "L"): Video = video(n, prefix).copy(duration = null, isLive = true)
