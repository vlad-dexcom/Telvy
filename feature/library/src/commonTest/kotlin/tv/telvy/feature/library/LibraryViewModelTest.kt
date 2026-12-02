@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.library

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.testing.FakeClock
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.core.ui.component.ChannelTarget
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.PlaybackSubject
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.data.youtube.testing.videoDetailsOf
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * [AuthenticatedYouTube] with pages scripted per `method:token` and per active account (item prefix "a"/"b").
 * Unscripted calls answer the account's first page without a next token.
 */
class ScriptedYouTube(private val auth: TestAuthRepository) : AuthenticatedYouTube by FakeAuthenticatedYouTube() {
    val calls = mutableListOf<String>()
    val feeds = mutableMapOf<String, AppResult<Page<FeedEntry>>>()
    val channels = mutableMapOf<String?, AppResult<Page<Channel>>>()

    /** While set, feed calls of these keys suspend until it completes. */
    val gates = mutableMapOf<String, CompletableDeferred<Unit>>()

    private fun prefix() = when (auth.activeAccount.value?.id) {
        accountA.id -> "a"
        accountB.id -> "b"
        else -> null
    }

    private suspend fun feed(method: String, page: PageToken?): AppResult<Page<FeedEntry>> {
        val key = "$method:${page?.value}"
        calls += key
        gates[key]?.await()
        val prefix = prefix() ?: return AppResult.Failure(AppError.AuthRequired(AuthRequiredReason.NotSignedIn, "x"))
        return feeds[key] ?: feedPage(1..3, prefix + method.first())
    }

    override suspend fun subscriptionsFeed(page: PageToken?) = feed("subscriptions", page)

    override suspend fun history(page: PageToken?) = feed("history", page)

    override suspend fun playlistEntries(id: PlaylistId, page: PageToken?) = feed(id.value, page)

    override suspend fun subscribedChannels(page: PageToken?): AppResult<Page<Channel>> {
        calls += "channels:${page?.value}"
        prefix() ?: return AppResult.Failure(AppError.AuthRequired(AuthRequiredReason.NotSignedIn, "x"))
        return channels[page?.value] ?: channelPage(1..2)
    }
}

@Suppress("TooManyFunctions") // One test per acceptance criterion.
class LibraryViewModelTest {
    private val logs = RecordingLogSink()
    private var previousSink: LogSink = Log.sink
    private var previousLevel = Log.minLevel
    private val local = FakeLocalWatchHistory()
    private val source = FakeYouTubeSource()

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

    private fun TestScope.viewModel(auth: AuthRepository, youtube: AuthenticatedYouTube): LibraryViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return LibraryViewModel(youtube, auth, local, source)
    }

    private fun signedIn() = TestAuthRepository(accounts = listOf(accountA, accountB), active = accountA)

    private fun LibraryViewModel.items(section: LibrarySection) =
        state.value.feeds[section]?.items.orEmpty().map { (it.item as ContentItem.VideoItem).video.id }

    /**
     * video-card-menu AC-7, AC-19: `videoDetails` only for an ID-less card after prepareChannel; an identity switch
     * clears the lookup and its cache; no IDs or titles in the state's toString() or the logs.
     */
    @Test
    fun videoCardMenuAc7LookupWiringAndIdentitySwitch() = runTest {
        val auth = signedIn()
        val idless = (1..20).map { video(it, "as").copy(channel = ChannelRef(null, "Private Channel")) }
        val youtube = ScriptedYouTube(auth).apply {
            feeds["subscriptions:null"] =
                AppResult.Success(Page(idless.map { FeedEntry(ContentItem.VideoItem(it), null) }, null))
        }
        val vm = viewModel(auth, youtube)
        advanceUntilIdle()
        assertEquals(20, vm.items(LibrarySection.Subscriptions).size)
        val lookups = { source.calls.count { it.startsWith("videoDetails") } }
        assertEquals(0, lookups())
        val channel = ChannelId("UC" + "k".repeat(22))
        val resolved = idless[0].copy(channel = ChannelRef(channel, "x"))
        source.videoDetailsResult = AppResult.Success(videoDetailsOf(resolved))
        vm.prepareChannel(idless[0])
        advanceUntilIdle()
        assertEquals(1, lookups())
        assertEquals(ChannelTarget.Resolved(idless[0].id, channel), vm.state.value.channelTarget)
        vm.openChannel(idless[0])
        advanceUntilIdle()
        assertEquals(channel, vm.state.value.channelToOpen)
        val text = vm.state.value.toString() + logs.entries.joinToString { it.message }
        listOf(idless[0].id.value, channel.value, idless[0].title, "Private Channel").forEach {
            assertFalse(text.contains(it), "AC-19 leaked: $it")
        }

        auth.activeAccount.value = accountB
        advanceUntilIdle()
        assertNull(vm.state.value.channelTarget)
        assertNull(vm.state.value.channelToOpen)
        vm.prepareChannel(idless[0])
        advanceUntilIdle()
        assertEquals(2, lookups(), "the cache was cleared")
    }

    /** AC-15: Subscriptions first (channels + feed); other sections load only when selected. */
    @Test
    fun ac15SignedInLoadsSectionsLazily() = runTest {
        val auth = signedIn()
        val youtube = ScriptedYouTube(auth)
        val vm = viewModel(auth, youtube)
        advanceUntilIdle()
        assertEquals(LibrarySection.Subscriptions, vm.state.value.selected)
        assertEquals(setOf("channels:null", "subscriptions:null"), youtube.calls.toSet())
        assertEquals(2, vm.state.value.channels.items.size)
        assertEquals(3, vm.items(LibrarySection.Subscriptions).size)

        vm.select(LibrarySection.History)
        vm.select(LibrarySection.WatchLater)
        vm.select(LibrarySection.Liked)
        advanceUntilIdle()
        assertEquals(listOf("history:null", "WL:null", "LL:null"), youtube.calls.drop(2))
        assertEquals(HistorySource.Account, vm.state.value.historySource)
    }

    /** AC-15: loadMore follows `next` until null. */
    @Test
    fun ac15LoadMoreFollowsNext() = runTest {
        val auth = signedIn()
        val youtube = ScriptedYouTube(auth).apply {
            feeds["subscriptions:null"] = feedPage(1..3, "as", next = "p2")
            feeds["subscriptions:p2"] = feedPage(4..6, "as", next = null)
        }
        val vm = viewModel(auth, youtube)
        advanceUntilIdle()
        vm.loadMore()
        advanceUntilIdle()
        vm.loadMore()
        advanceUntilIdle()
        assertEquals(listOf("subscriptions:null", "subscriptions:p2"), youtube.calls.filter { it.startsWith("sub") })
        assertEquals(6, vm.items(LibrarySection.Subscriptions).size)
        assertTrue(vm.state.value.feeds.getValue(LibrarySection.Subscriptions).endReached)
    }

    /** AC-15: one failing section has its error and Retry; others are unaffected; refresh reloads loaded sections. */
    @Test
    fun ac15FailureRetryAndRefresh() = runTest {
        val auth = signedIn()
        val youtube = ScriptedYouTube(auth).apply { feeds["LL:null"] = AppResult.Failure(AppError.Network("offline")) }
        val vm = viewModel(auth, youtube)
        advanceUntilIdle()
        vm.select(LibrarySection.Liked)
        advanceUntilIdle()
        assertEquals(AppError.Network("offline"), vm.state.value.feeds.getValue(LibrarySection.Liked).error)
        assertNull(vm.state.value.prompt)
        assertEquals(3, vm.items(LibrarySection.Subscriptions).size)
        assertNull(vm.state.value.feeds.getValue(LibrarySection.Subscriptions).error)

        youtube.feeds.remove("LL:null")
        vm.retry()
        advanceUntilIdle()
        assertEquals(3, vm.items(LibrarySection.Liked).size)

        youtube.calls.clear()
        vm.refresh()
        advanceUntilIdle()
        assertEquals(setOf("subscriptions:null", "channels:null", "LL:null"), youtube.calls.toSet())
    }

    /** AC-16: guest → History from local guest rows (live), account sections prompt, no account call. */
    @Test
    fun ac16GuestUsesLocalHistory() = runTest {
        local.put(HistoryOwner.Guest, localEntry(1, 30.seconds))
        local.put(HistoryOwner.account(accountA.id), localEntry(2, 30.seconds))
        val auth = TestAuthRepository()
        val fake = FakeAuthenticatedYouTube()
        val vm = viewModel(auth, fake)
        advanceUntilIdle()
        assertEquals(LibrarySection.History, vm.state.value.selected)
        assertEquals(HistorySource.Local, vm.state.value.historySource)
        assertEquals(listOf(videoId(1)), vm.items(LibrarySection.History))
        assertTrue(vm.state.value.feeds.getValue(LibrarySection.History).endReached)

        local.put(HistoryOwner.Guest, localEntry(3, 30.seconds))
        advanceUntilIdle()
        assertEquals(setOf(videoId(1), videoId(3)), vm.items(LibrarySection.History).toSet())

        listOf(LibrarySection.Subscriptions, LibrarySection.WatchLater, LibrarySection.Liked).forEach {
            vm.select(it)
            advanceUntilIdle()
            assertEquals(SignInPrompt.SignIn, vm.state.value.prompt, "$it")
        }
        assertTrue(fake.calls.isEmpty())
    }

    /** AC-16a: nothing is requested or shown while loading; then the loaded identity decides. */
    @Test
    fun ac16aLoadingShowsNothingThenTheLoadedAccount() = runTest {
        local.put(HistoryOwner.Guest, localEntry(1, 30.seconds))
        local.reads = 0
        val auth = TestAuthRepository(loadState = AuthLoadState.Loading)
        val youtube = ScriptedYouTube(auth)
        val vm = viewModel(auth, youtube)
        val seen = mutableListOf<LibraryUiState>()
        backgroundScope.launch { vm.state.collect { seen += it } }
        advanceUntilIdle()
        assertTrue(vm.state.value.accountLoading)
        assertNull(vm.state.value.prompt)
        assertTrue(youtube.calls.isEmpty())
        assertEquals(0, local.reads)

        auth.finishLoading(accounts = listOf(accountA), active = accountA)
        advanceUntilIdle()
        assertFalse(vm.state.value.accountLoading)
        assertEquals(LibrarySection.Subscriptions, vm.state.value.selected)
        assertEquals(0, local.reads)
        assertTrue(seen.none { it.historySource == HistorySource.Local && it.feeds.isNotEmpty() })
        assertTrue(seen.none { it.prompt != null })
    }

    /** AC-16a (review regression): Loaded reaching the VM before the loaded account never shows the guest state. */
    @Test
    fun ac16aLoadedBeforeTheAccountNeverShowsTheGuest() = runTest {
        local.put(HistoryOwner.Guest, localEntry(1, 30.seconds))
        val base = TestAuthRepository(loadState = AuthLoadState.Loading)
        val youtube = ScriptedYouTube(base)
        val vm = viewModel(laggingAccounts(base), youtube)
        val seen = mutableListOf<LibraryUiState>()
        backgroundScope.launch { vm.state.collect { seen += it } }
        advanceUntilIdle()
        base.finishLoading(accounts = listOf(accountA), active = accountA)
        advanceUntilIdle()
        assertEquals(accountA, vm.state.value.account)
        assertEquals(LibrarySection.Subscriptions, vm.state.value.selected)
        assertTrue(seen.none { !it.accountLoading && it.account == null }, "$seen")
    }

    /** AC-16a: StorageUnavailable behaves as guest, with the StorageUnavailable prompt on account sections. */
    @Test
    fun ac16aStorageUnavailableIsGuest() = runTest {
        val auth = TestAuthRepository(loadState = AuthLoadState.StorageUnavailable)
        val fake = FakeAuthenticatedYouTube()
        val vm = viewModel(auth, fake)
        advanceUntilIdle()
        assertEquals(LibrarySection.History, vm.state.value.selected)
        assertNull(vm.state.value.prompt)
        vm.select(LibrarySection.WatchLater)
        assertEquals(SignInPrompt.StorageUnavailable, vm.state.value.prompt)
        assertTrue(fake.calls.isEmpty())
    }

    /** AC-17: AuthRequired reasons map to prompts, not errors. */
    @Test
    fun ac17AuthRequiredMapsToPrompts() = runTest {
        mapOf(
            AuthRequiredReason.NotSignedIn to SignInPrompt.SignIn,
            AuthRequiredReason.ReauthRequired to SignInPrompt.SignInAgain,
            AuthRequiredReason.SecureStorageUnavailable to SignInPrompt.StorageUnavailable,
        ).forEach { (reason, prompt) ->
            val auth = signedIn()
            val youtube = ScriptedYouTube(auth).apply {
                feeds["history:null"] = AppResult.Failure(AppError.AuthRequired(reason, "x"))
            }
            val vm = viewModel(auth, youtube)
            advanceUntilIdle()
            vm.select(LibrarySection.History)
            advanceUntilIdle()
            assertEquals(prompt, vm.state.value.prompt, "$reason")
        }
    }

    /** AC-18: an account change drops every item of the previous identity and reloads as the new one. */
    @Test
    fun ac18AccountChangeDropsPreviousItems() = runTest {
        val auth = signedIn()
        val youtube = ScriptedYouTube(auth)
        val vm = viewModel(auth, youtube)
        advanceUntilIdle()
        vm.select(LibrarySection.History)
        advanceUntilIdle()
        assertTrue(vm.items(LibrarySection.History).isNotEmpty())

        auth.switchTo(accountB.id)
        runCurrent()
        val previous = (1..3).flatMap { listOf(videoId(it, "as"), videoId(it, "ah")) }.toSet()
        val afterSwitch = vm.state.value.feeds.values.flatMap { list -> list.items.map { it.item } }
        assertTrue(afterSwitch.none { it is ContentItem.VideoItem && it.video.id in previous }, "$afterSwitch")
        assertEquals(accountB, vm.state.value.account)
        advanceUntilIdle()
        assertEquals((1..3).map { videoId(it, "bh") }, vm.items(LibrarySection.History))
        assertFalse(LibrarySection.Subscriptions in vm.state.value.feeds)

        local.put(HistoryOwner.Guest, localEntry(9, 30.seconds))
        auth.signOut(accountB.id)
        advanceUntilIdle()
        assertEquals(HistorySource.Local, vm.state.value.historySource)
        assertEquals(listOf(videoId(9)), vm.items(LibrarySection.History))
        vm.select(LibrarySection.Liked)
        assertEquals(SignInPrompt.SignIn, vm.state.value.prompt)
    }

    /** AC-19: two-step clear of the guest's local rows only; not offered for account history. */
    @Test
    fun ac19ClearHistory() = runTest {
        local.put(HistoryOwner.Guest, localEntry(1, 30.seconds))
        local.put(HistoryOwner.account(accountA.id), localEntry(2, 30.seconds))
        val vm = viewModel(TestAuthRepository(), FakeAuthenticatedYouTube())
        advanceUntilIdle()
        vm.requestClearHistory()
        assertTrue(vm.state.value.confirmingClear)
        vm.cancelClearHistory()
        advanceUntilIdle()
        assertFalse(vm.state.value.confirmingClear)
        assertEquals(1, local.of(HistoryOwner.Guest).size)

        vm.requestClearHistory()
        vm.confirmClearHistory()
        advanceUntilIdle()
        assertTrue(local.of(HistoryOwner.Guest).isEmpty())
        assertEquals(1, local.of(HistoryOwner.account(accountA.id)).size)
        assertTrue(vm.items(LibrarySection.History).isEmpty())

        val auth = signedIn()
        val account = viewModel(auth, ScriptedYouTube(auth))
        advanceUntilIdle()
        account.select(LibrarySection.History)
        account.requestClearHistory()
        assertFalse(account.state.value.confirmingClear)
    }

    /** AC-20: no fixture title, channel, ID, continuation, account name or e-mail in logs or toString(). */
    @Test
    fun ac20NothingPrivateIsLogged() = runTest {
        val auth = signedIn()
        val youtube = ScriptedYouTube(auth).apply {
            feeds["subscriptions:null"] = feedPage(1..3, "as", next = Continuation)
            feeds["subscriptions:$Continuation"] = AppResult.Failure(AppError.Network("offline"))
            feeds["history:null"] = AppResult.Failure(AppError.AuthRequired(AuthRequiredReason.ReauthRequired, "x"))
        }
        val vm = viewModel(auth, youtube)
        advanceUntilIdle()
        vm.loadMore()
        vm.select(LibrarySection.History)
        advanceUntilIdle()

        val fake = FakeAuthenticatedYouTube().apply {
            startWatchSessionResult = AppResult.Failure(AppError.Network("offline"))
            videoStateResult = AppResult.Failure(AppError.Network("offline"))
        }
        val history = DefaultPlaybackHistory(fake, auth, local, FakeSettings(), FakeClock(), backgroundScope)
        history.resumePosition(videoId(1, "as"), 600.seconds)
        history.startRecording(
            PlaybackSubject(videoId(1, "as"), "Fixture title as1", fixtureChannel, 600.seconds, false),
        ).finish(30.seconds)
        advanceUntilIdle()

        val forbidden = listOf(
            "Fixture title", fixtureChannel.name, fixtureChannel.id!!.value, videoId(1, "as").value, Continuation,
            accountA.displayName, accountA.id, EmailA, accountB.displayName, EmailB,
        )
        assertTrue(logs.entries.isNotEmpty())
        val texts = logs.entries.map { it.message } + vm.state.value.toString()
        texts.forEach { text -> forbidden.forEach { assertFalse(it in text, "'$it' in '$text'") } }
    }
}
