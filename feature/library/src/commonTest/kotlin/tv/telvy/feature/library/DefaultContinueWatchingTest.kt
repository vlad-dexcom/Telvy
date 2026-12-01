@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.library

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.LogSink
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.model.Account
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.testing.FakeClock
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.ContinueWatchingSource
import tv.telvy.data.youtube.api.ContinueWatchingState
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.HistoryRemoval
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.PlaybackSubject
import tv.telvy.data.youtube.api.WatchProgress
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** continue-watching §3.4: DefaultContinueWatching (AC-8…AC-12). */
@Suppress("TooManyFunctions")
class DefaultContinueWatchingTest {
    private val logs = RecordingLogSink()
    private var previousSink: LogSink = Log.sink
    private var previousLevel = Log.minLevel
    private val clock = FakeClock(Instant.fromEpochMilliseconds(1_000_000))
    private val local = FakeLocalWatchHistory(now = { clock.now })
    private val fake = FakeAuthenticatedYouTube()
    private val changes = HistoryChanges()
    private var resolves = 0

    /** When set, the next history() call waits for it (one call only). */
    private var historyGate: CompletableDeferred<Unit>? = null
    private val youtube = object : AuthenticatedYouTube by fake {
        override suspend fun history(page: PageToken?): AppResult<Page<FeedEntry>> {
            historyGate?.let {
                historyGate = null
                it.await()
            }
            return fake.history(page)
        }
    }
    private val ownerA = HistoryOwner.account(accountA.id)

    @BeforeTest
    fun installSink() {
        previousSink = Log.sink
        previousLevel = Log.minLevel
        Log.sink = logs
        Log.minLevel = LogLevel.Verbose
    }

    @AfterTest
    fun restoreSink() {
        Log.sink = previousSink
        Log.minLevel = previousLevel
    }

    private fun signedIn(active: Account? = accountA) =
        TestAuthRepository(accounts = listOf(accountA, accountB), active = active)

    private fun TestScope.source(auth: TestAuthRepository) = DefaultContinueWatching(
        youtube = { resolves++.let { youtube } },
        auth = auth,
        local = local,
        changes = changes,
        clock = clock,
        scope = backgroundScope,
    )

    /** Collects [source] from now on; the list grows with every emission. */
    private fun TestScope.states(
        source: ContinueWatchingSource,
        limit: Int = ContinueWatchingSource.DEFAULT_LIMIT,
    ): List<ContinueWatchingState> {
        val out = mutableListOf<ContinueWatchingState>()
        backgroundScope.launch { source.observe(limit).collect { out += it } }
        runCurrent()
        return out
    }

    private val List<ContinueWatchingState>.ready get() = assertIs<ContinueWatchingState.Ready>(last())

    private fun ContinueWatchingState.Ready.ids(): List<Int> =
        items.map { it.video.id.value.trimStart('v', '0').toInt() }

    private fun later(by: Duration = 1.seconds) = clock.advanceBy(by)

    private suspend fun write(owner: HistoryOwner, n: Int, position: Duration, duration: Duration? = 600.seconds) {
        later()
        local.put(owner, localEntry(n, position, duration))
    }

    private fun server(n: Int, progress: WatchProgress? = null, live: Boolean = false): FeedEntry {
        val video = video(n).let { if (live) it.copy(isLive = true, duration = null) else it }
        return FeedEntry(ContentItem.VideoItem(video), progress, HistoryRemoval("removal-token-$n"))
    }

    private fun page(vararg entries: FeedEntry) = AppResult.Success(Page(entries.toList(), null))

    private val historyCalls get() = fake.calls.count { it.startsWith("history") }

    private fun assertNoContentLogged() {
        val logged = logs.entries.joinToString("\n") { it.message }
        listOf("Fixture title", "v00", accountA.id, accountB.id, "removal-token").forEach {
            assertFalse(it in logged, "log contains $it")
        }
    }

    // ---- AC-8

    @Test
    fun ac8GuestRowsFollowRuleUNewestFirstWithoutTheAccount() = runTest {
        listOf(5, 10, 300, 569, 570, 581).forEachIndexed { i, s -> write(HistoryOwner.Guest, i + 1, s.seconds) }
        write(HistoryOwner.Guest, 7, 600.seconds) // completed
        write(HistoryOwner.Guest, 8, 120.seconds, duration = null) // unknown duration
        write(ownerA, 9, 120.seconds) // another owner
        val source = source(TestAuthRepository())
        val states = states(source)
        assertEquals(ContinueWatchingState.Loading, states.first())
        val ready = states.ready
        assertNull(ready.accountId)
        assertEquals(listOf(4, 3, 2), ready.ids())
        assertTrue(ready.items.all { it.removal == null })
        assertEquals(WatchProgress(569f / 600f, 569.seconds), ready.items.first().progress)
        assertEquals(listOf(4, 3), states(source, limit = 2).ready.ids())
        assertEquals(0, resolves, "the guest resolved AuthenticatedYouTube")

        // A new guest playback shows up without refresh().
        write(HistoryOwner.Guest, 10, 100.seconds)
        runCurrent()
        assertEquals(listOf(10, 4, 3, 2), states.ready.ids())
        assertEquals(0, resolves)
        assertTrue(fake.calls.isEmpty())
        assertNoContentLogged()
    }

    // ---- AC-9

    @Test
    fun ac9AccountMergePendingFirstServerOrderRuleU() = runTest {
        write(HistoryOwner.Guest, 7, 100.seconds)
        fake.historyResult = page(
            server(1, WatchProgress(0.4f)),
            server(2),
            server(3, WatchProgress(0.97f)),
            server(4, WatchProgress(0.5f), live = true),
            server(5, WatchProgress(0.3f)),
            server(1, WatchProgress(0.1f)), // duplicate: first occurrence wins
        )
        val source = source(signedIn())
        val states = states(source)
        assertEquals(listOf(1, 5), states.ready.ids())
        assertEquals(accountA.id, states.ready.accountId)

        // After the fetch started: E completed locally, F recorded and finished in this process.
        write(ownerA, 5, 600.seconds)
        write(ownerA, 6, 120.seconds)
        changes.emitFinished(RecordingFinished(ownerA, videoId(6)))
        runCurrent()
        val ready = states.ready
        assertEquals(listOf(6, 1), ready.ids())
        assertNull(ready.items[0].removal)
        assertEquals(WatchProgress(0.2f, 120.seconds), ready.items[0].progress)
        assertEquals(HistoryRemoval("removal-token-1"), ready.items[1].removal)
        assertEquals(WatchProgress(0.4f, 240.seconds), ready.items[1].progress)

        // Two further fetches that still do not list F keep it first.
        advanceTimeBy(DefaultContinueWatching.RefetchDelay + 1.milliseconds)
        later()
        source.refresh()
        runCurrent()
        assertEquals(3, historyCalls)
        assertEquals(6, states.ready.ids().first())

        // A fetch that started after F's recording and lists F ends the pending state: server order.
        fake.historyResult = page(server(1, WatchProgress(0.4f)), server(6, WatchProgress(0.25f)))
        later()
        source.refresh()
        runCurrent()
        assertEquals(listOf(1, 6), states.ready.ids())
        assertEquals(WatchProgress(0.25f, 150.seconds), states.ready.items[1].progress, "server progress is newer")

        // A finished recording of A moves A to the front with its removal and the local position.
        fake.historyResult = page(server(6, WatchProgress(0.25f)), server(1, WatchProgress(0.4f)))
        source.refresh()
        runCurrent()
        assertEquals(listOf(6, 1), states.ready.ids())
        write(ownerA, 1, 200.seconds)
        changes.emitFinished(RecordingFinished(ownerA, videoId(1)))
        runCurrent()
        assertEquals(listOf(1, 6), states.ready.ids())
        val a = states.ready.items.first()
        assertEquals(WatchProgress(200f / 600f, 200.seconds), a.progress)
        assertEquals(HistoryRemoval("removal-token-1"), a.removal)
        assertTrue(states.none { it is ContinueWatchingState.Ready && it.ids().contains(7) }, "guest row shown")
        assertNoContentLogged()
    }

    @Test
    fun ac9ALocalRowReplacesServerProgressOnlyWhenWrittenAfterTheFetchStarted() = runTest {
        write(ownerA, 1, 300.seconds) // before the fetch
        later()
        fake.historyResult = page(server(1, WatchProgress(0.4f)))
        val states = states(source(signedIn()))
        assertEquals(WatchProgress(0.4f, 240.seconds), states.ready.items.single().progress)
        write(ownerA, 1, 300.seconds) // after the fetch started
        runCurrent()
        assertEquals(WatchProgress(0.5f, 300.seconds), states.ready.items.single().progress)
    }

    // ---- AC-10

    @Test
    fun ac10FinishedRecordingsRefetchDebouncedOnlyForTheAccount() = runTest {
        fake.historyResult = page(server(1, WatchProgress(0.4f)))
        val source = source(signedIn())
        val states = states(source)
        assertEquals(1, historyCalls)

        changes.emitFinished(RecordingFinished(ownerA, videoId(1)))
        advanceTimeBy(1.seconds)
        changes.emitFinished(RecordingFinished(ownerA, videoId(2)))
        advanceTimeBy(DefaultContinueWatching.RefetchDelay - 1.milliseconds)
        assertEquals(1, historyCalls, "refetched before RefetchDelay")
        advanceTimeBy(2.milliseconds)
        assertEquals(2, historyCalls, "two finishes within RefetchDelay → one call")

        changes.emitFinished(RecordingFinished(HistoryOwner.account(accountB.id), videoId(1)))
        changes.emitFinished(RecordingFinished(HistoryOwner.Guest, videoId(1)))
        advanceTimeBy(DefaultContinueWatching.RefetchDelay * 2)
        assertEquals(2, historyCalls, "another owner's finish triggered a load")

        source.refresh()
        runCurrent()
        assertEquals(3, historyCalls)

        val last = states.ready
        fake.historyResult = AppResult.Failure(AppError.Network("offline"))
        source.refresh()
        runCurrent()
        assertEquals(4, historyCalls)
        assertEquals(last, states.last(), "a failing refetch replaced the last Ready")
        assertTrue(logs.entries.any { it.message == "History load failed: Network" })
        assertNoContentLogged()
    }

    @Test
    fun ac10AFailingFirstFetchIsFailed() = runTest {
        fake.historyResult = AppResult.Failure(AppError.Network("offline"))
        val states = states(source(signedIn()))
        val failed = assertIs<ContinueWatchingState.Failed>(states.last())
        assertEquals(accountA.id, failed.accountId)
        assertIs<AppError.Network>(failed.error)
        assertFalse(accountA.id in failed.toString())
    }

    // ---- AC-11

    @Test
    fun ac11SwitchingDropsTheLoadOfThePreviousIdentity() = runTest {
        fake.historyResult = page(server(1, WatchProgress(0.4f)))
        val held = CompletableDeferred<Unit>()
        historyGate = held
        val auth = signedIn()
        val states = states(source(auth))
        assertEquals(listOf<ContinueWatchingState>(ContinueWatchingState.Loading), states)

        auth.switchTo(accountB.id)
        runCurrent()
        held.complete(Unit)
        runCurrent()
        assertEquals(accountB.id, states.ready.accountId)
        assertTrue(states.none { it is ContinueWatchingState.Ready && it.accountId == accountA.id }, "A's result shown")

        write(HistoryOwner.Guest, 3, 100.seconds)
        auth.signOut(accountB.id)
        runCurrent()
        assertEquals(ContinueWatchingState.Loading, states[states.size - 2])
        assertNull(states.ready.accountId)
        assertEquals(listOf(3), states.ready.ids())
    }

    @Test
    fun ac11NothingIsRequestedWhileTheAccountStateLoads() = runTest {
        val auth = TestAuthRepository(loadState = AuthLoadState.Loading)
        val states = states(source(auth))
        advanceTimeBy(10.seconds)
        assertEquals(listOf<ContinueWatchingState>(ContinueWatchingState.Loading), states)
        assertEquals(0, resolves)
        assertEquals(0, local.reads)
    }

    // ---- AC-12

    @Test
    fun ac12GuestRemovalDeletesTheLocalRow() = runTest {
        write(HistoryOwner.Guest, 1, 100.seconds)
        write(HistoryOwner.Guest, 2, 100.seconds)
        val source = source(TestAuthRepository())
        val states = states(source)
        val item = states.ready.items.first { it.video.id == videoId(1) }
        assertEquals(AppResult.Success(Unit), source.remove(null, item))
        runCurrent()
        assertNull(local.rows.value[HistoryOwner.Guest to videoId(1)])
        assertEquals(listOf(2), states.ready.ids())
        assertTrue(fake.calls.isEmpty())
    }

    @Test
    fun ac12AccountRemovalCallsYouTubeThenDeletesTheLocalRow() = runTest {
        write(ownerA, 1, 100.seconds)
        write(HistoryOwner.Guest, 1, 100.seconds)
        fake.historyResult = page(server(1, WatchProgress(0.4f)), server(2, WatchProgress(0.5f)))
        val source = source(signedIn())
        val states = states(source)
        val item = states.ready.items.first { it.video.id == videoId(1) }

        fake.removeFromHistoryResult = AppResult.Failure(AppError.Network("offline"))
        assertIs<AppError.Network>(assertIs<AppResult.Failure>(source.remove(accountA.id, item)).error)
        assertTrue(local.rows.value.containsKey(ownerA to videoId(1)), "local row deleted after a failure")
        assertEquals(listOf(1, 2), states.ready.ids())

        fake.removeFromHistoryResult = AppResult.Success(Unit)
        assertEquals(AppResult.Success(Unit), source.remove(accountA.id, item))
        runCurrent()
        assertEquals(listOf(HistoryRemoval("removal-token-1"), HistoryRemoval("removal-token-1")), fake.removals)
        assertFalse(local.rows.value.containsKey(ownerA to videoId(1)))
        assertTrue(local.rows.value.containsKey(HistoryOwner.Guest to videoId(1)), "the guest's row was touched")
        assertEquals(listOf(2), states.ready.ids())

        // A second removal of the same video sends nothing; a refetch still listing it does not bring it back.
        assertEquals(AppResult.Success(Unit), source.remove(accountA.id, item))
        assertEquals(2, fake.calls.count { it.startsWith("removeFromHistory") })
        source.refresh()
        runCurrent()
        assertEquals(listOf(2), states.ready.ids())

        // A new recording of it does.
        write(ownerA, 1, 150.seconds)
        changes.emitFinished(RecordingFinished(ownerA, videoId(1)))
        runCurrent()
        assertEquals(listOf(1, 2), states.ready.ids())
        assertNoContentLogged()
    }

    @Test
    fun ac12ConcurrentRemovalsOfOneVideoAreSerialised() = runTest {
        fake.historyResult = page(server(1, WatchProgress(0.4f)))
        val source = source(signedIn())
        val item = states(source).ready.items.single()
        val first = async { source.remove(accountA.id, item) }
        val second = async { source.remove(accountA.id, item) }
        assertEquals(AppResult.Success(Unit), first.await())
        assertEquals(AppResult.Success(Unit), second.await())
        assertEquals(1, fake.calls.count { it.startsWith("removeFromHistory") })
    }

    @Test
    fun ac12LocalOnlyItemFetchesOnceForItsRemoval() = runTest {
        fake.historyResult = page(server(1, WatchProgress(0.4f)))
        val source = source(signedIn())
        val states = states(source)
        write(ownerA, 6, 120.seconds)
        changes.emitFinished(RecordingFinished(ownerA, videoId(6)))
        runCurrent()
        val pending = states.ready.items.first()
        assertEquals(videoId(6), pending.video.id)
        assertNull(pending.removal)
        val calls = historyCalls

        // Still not listed: Unsupported, nothing changes.
        val error = assertIs<AppResult.Failure>(source.remove(accountA.id, pending)).error
        assertEquals(UnavailableReason.Unsupported, assertIs<AppError.Unavailable>(error).reason)
        assertEquals(calls + 1, historyCalls)
        assertTrue(fake.calls.none { it.startsWith("removeFromHistory") })
        assertTrue(local.rows.value.containsKey(ownerA to videoId(6)))

        // Listed now: removed with the new token.
        fake.historyResult = page(server(6, WatchProgress(0.2f)), server(1, WatchProgress(0.4f)))
        assertEquals(AppResult.Success(Unit), source.remove(accountA.id, pending))
        assertEquals(calls + 2, historyCalls)
        assertEquals(listOf(HistoryRemoval("removal-token-6")), fake.removals)
        runCurrent()
        assertEquals(listOf(1), states.ready.ids())
        assertFalse(local.rows.value.containsKey(ownerA to videoId(6)))
    }

    @Test
    fun ac12AStaleIdentityIsRefusedWithoutACall() = runTest {
        fake.historyResult = page(server(1, WatchProgress(0.4f)))
        val auth = signedIn()
        val source = source(auth)
        val item = states(source).ready.items.single()
        auth.switchTo(accountB.id)
        val error = assertIs<AppResult.Failure>(source.remove(accountA.id, item)).error
        assertEquals(AuthRequiredReason.NotSignedIn, assertIs<AppError.AuthRequired>(error).reason)
        assertIs<AppResult.Failure>(source.remove(null, item))
        assertTrue(fake.calls.none { it.startsWith("removeFromHistory") })
    }

    @Test
    fun ac12PlaybackHistorySignalsEachRecordingThatWroteOnce() = runTest {
        val settings = FakeSettings()
        val events = mutableListOf<RecordingFinished>()
        backgroundScope.launch { changes.recordingFinished.collect { events += it } }
        val history = DefaultPlaybackHistory(fake, signedIn(), local, settings, clock, backgroundScope, changes)
        val subject = PlaybackSubject(videoId(1), "Fixture title v1", fixtureChannel, 600.seconds, isLive = false)
        runCurrent()

        val recording = history.startRecording(subject)
        recording.onProgress(30.seconds, isPlaying = true)
        recording.finish(40.seconds)
        recording.finish(41.seconds)
        runCurrent()
        assertEquals(listOf(RecordingFinished(ownerA, videoId(1))), events)
        assertFalse(videoId(1).value in events.single().toString())

        settings.set(AppSettings.RecordWatchHistory, false)
        history.startRecording(subject).finish(50.seconds)
        history.startRecording(subject.copy(isLive = true)).finish(50.seconds)
        runCurrent()
        assertEquals(1, events.size, "a recording that wrote nothing signalled")
    }

    // ---- PR-C2 follow-ups of the #78 review

    /**
     * #78 review (3): pending videos survive a collector that subscribes again, and a recording that finished while
     * nobody observed still makes its video pending; an identity change drops them.
     */
    @Test
    fun ac9PendingVideosSurviveResubscriptionAndUnobservedFinishes() = runTest {
        fake.historyResult = page(server(1, WatchProgress(0.4f)))
        val source = source(signedIn())
        val first = mutableListOf<ContinueWatchingState>()
        val job = backgroundScope.launch { source.observe().collect { first += it } }
        runCurrent()
        later()
        write(ownerA, 6, 120.seconds)
        changes.emitFinished(RecordingFinished(ownerA, videoId(6)))
        runCurrent()
        assertEquals(listOf(6, 1), first.ready.ids())
        job.cancel()
        runCurrent()

        // Nobody observes: F2 finishes anyway.
        write(ownerA, 7, 130.seconds)
        changes.emitFinished(RecordingFinished(ownerA, videoId(7)))
        runCurrent()

        val again = states(source)
        assertEquals(listOf(7, 6, 1), again.ready.ids())

        // A switch away and back starts a new session without the old pending videos.
        val auth = signedIn()
        val other = source(auth)
        val switched = states(other)
        assertEquals(listOf(1), switched.ready.ids())
        auth.activeAccount.value = accountB
        runCurrent()
        auth.activeAccount.value = accountA
        runCurrent()
        assertEquals(listOf(1), switched.ready.ids())
    }

    /** #78 review (2): at most MAX_SUPPRESSED removed videos are remembered per owner, the oldest forgotten first. */
    @Test
    fun ac12SuppressedVideosAreBoundedPerOwner() = runTest {
        val count = DefaultContinueWatching.MAX_SUPPRESSED + 1
        fake.historyResult = page(*(1..count).map { server(it, WatchProgress(0.4f)) }.toTypedArray())
        val source = source(signedIn())
        val states = states(source, limit = count)
        assertEquals(count, states.ready.items.size)
        val items = states.ready.items
        items.forEach { item ->
            later()
            assertEquals(AppResult.Success(Unit), source.remove(accountA.id, item))
        }
        // The page still lists every removed video: only the oldest removal is no longer suppressed.
        source.refresh()
        runCurrent()
        assertEquals(listOf(1), states.ready.ids())
    }
}
