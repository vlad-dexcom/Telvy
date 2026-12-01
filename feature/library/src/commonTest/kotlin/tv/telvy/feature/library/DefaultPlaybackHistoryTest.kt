@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.library

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogSink
import tv.telvy.core.model.Account
import tv.telvy.core.model.VideoId
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.testing.FakeClock
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.PlaybackHistory
import tv.telvy.data.youtube.api.PlaybackRecording
import tv.telvy.data.youtube.api.PlaybackSubject
import tv.telvy.data.youtube.api.Rating
import tv.telvy.data.youtube.api.VideoAccountState
import tv.telvy.data.youtube.api.WatchProgress
import tv.telvy.data.youtube.api.WatchSession
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import tv.telvy.data.youtube.testing.WatchReport
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Suppress("TooManyFunctions") // One test per acceptance criterion.
class DefaultPlaybackHistoryTest {
    private val logs = RecordingLogSink()
    private var previousSink: LogSink = Log.sink
    private val fake = FakeAuthenticatedYouTube()
    private var youtube: AuthenticatedYouTube = fake
    private val local = FakeLocalWatchHistory()
    private val settings = FakeSettings()
    private val ownerA = HistoryOwner.account(accountA.id)
    private val ownerB = HistoryOwner.account(accountB.id)
    private val v = videoId(1)
    private val subject = PlaybackSubject(v, "Fixture title", fixtureChannel, 600.seconds, isLive = false)

    @BeforeTest
    fun installSink() {
        previousSink = Log.sink
        Log.sink = logs
    }

    @AfterTest
    fun restoreSink() {
        Log.sink = previousSink
    }

    private fun TestScope.history(auth: TestAuthRepository) =
        DefaultPlaybackHistory(youtube, auth, local, settings, FakeClock(), backgroundScope)

    private fun guest() = TestAuthRepository()

    private fun signedIn(active: Account = accountA) =
        TestAuthRepository(accounts = listOf(accountA, accountB), active = active)

    private fun progress(fraction: Float, position: Duration? = null) = AppResult.Success(
        VideoAccountState(v, Rating.None, null, null, null, WatchProgress(fraction, position)),
    )

    private fun localPositions(owner: HistoryOwner) =
        local.writes.filter { it.first == owner }.map { it.second.position }

    /** AC-8: a local row from MinResume on, or completed, decides alone, within [10 s, duration − 20 s]. */
    @Test
    fun ac8ResumeFromLocal() = runTest {
        val history = history(signedIn())
        suspend fun resumeWith(position: Duration): Duration? {
            local.put(ownerA, localEntry(1, position))
            return history.resumePosition(v, 600.seconds)
        }
        assertEquals(125.seconds, resumeWith(125.seconds))
        assertNull(resumeWith(590.seconds))
        assertNull(resumeWith(600.seconds)) // completed
        assertTrue(fake.calls.none { it.startsWith("videoState") }, "${fake.calls}")

        assertNull(history.resumePosition(v, null))
        assertNull(history.resumePosition(v, Duration.ZERO))
        assertTrue(history.startRecording(subject.copy(isLive = true)) === PlaybackRecording.None)
    }

    /**
     * AC-8: a local row before MinResume (a playback stopped right at its start, e.g. one that started at 0 before the
     * account's progress was known) does not hide the account's progress; as a guest it still gives null.
     */
    @Test
    fun ac8ShortLocalRowFallsBackToAccount() = runTest {
        local.put(ownerA, localEntry(1, 5.seconds))
        local.put(HistoryOwner.Guest, localEntry(1, 5.seconds))
        fake.videoStateResult = progress(0.45f, 270.seconds)
        assertEquals(270.seconds, history(signedIn()).resumePosition(v, 600.seconds))
        assertNull(history(guest()).resumePosition(v, 600.seconds))
    }

    /** AC-9: no local row and signed in → the account's progress, with the same window and timeout. */
    @Test
    fun ac9ResumeFromAccount() = runTest {
        val history = history(signedIn())
        fake.videoStateResult = progress(0.33f, 200.seconds)
        assertEquals(200.seconds, history.resumePosition(v, 600.seconds))
        fake.videoStateResult = progress(0.5f)
        assertEquals(300.seconds, history.resumePosition(v, 600.seconds))
        fake.videoStateResult = progress(0.97f)
        assertNull(history.resumePosition(v, 600.seconds))
        fake.videoStateResult = AppResult.Failure(AppError.Network("offline"))
        assertNull(history.resumePosition(v, 600.seconds))
    }

    /** AC-9: a videoState that never answers gives null after exactly ResumeLookupTimeout. */
    @Test
    fun ac9HangingAccountLookupTimesOut() = runTest {
        youtube = object : AuthenticatedYouTube by fake {
            override suspend fun videoState(video: VideoId) = awaitCancellation()
        }
        val history = history(signedIn())
        val start = testScheduler.currentTime
        assertNull(history.resumePosition(v, 600.seconds))
        assertEquals(PlaybackHistory.ResumeLookupTimeout, (testScheduler.currentTime - start).milliseconds)
    }

    /** AC-9: as a guest, videoState is never called. */
    @Test
    fun ac9GuestNeverAsksTheAccount() = runTest {
        fake.videoStateResult = progress(0.5f)
        assertNull(history(guest()).resumePosition(v, 600.seconds))
        assertTrue(fake.calls.isEmpty())
    }

    /** AC-10: start row, ≤ 1 row per 10 s of playing, one on pause, one on seek (target), one on finish. */
    @Test
    fun ac10LocalRecordingCadence() = runTest {
        val recording = history(guest()).startRecording(subject)
        runCurrent()
        for (s in 1..35) {
            recording.onProgress(s.seconds, isPlaying = true)
            advanceTimeBy(1.seconds)
        }
        recording.onProgress(35.seconds, isPlaying = false)
        recording.onSeek(35.seconds, 100.seconds)
        recording.finish(120.seconds)
        runCurrent()
        assertEquals(
            listOf(0, 11, 21, 31, 35, 100, 120).map { it.seconds },
            localPositions(HistoryOwner.Guest),
        )
        assertEquals(120.seconds, local.of(HistoryOwner.Guest).single().position)
    }

    /** AC-10: within 20 s of the end, or at ≥ 95 %, the row is stored as completed. */
    @Test
    fun ac10CompletedRows() = runTest {
        val history = history(guest())
        history.startRecording(subject).finish(585.seconds)
        val long = subject.copy(video = videoId(2), duration = 1000.seconds)
        history.startRecording(long).finish(960.seconds)
        runCurrent()
        assertEquals(600.seconds, local.of(HistoryOwner.Guest).single { it.video == v }.position)
        val second = local.of(HistoryOwner.Guest).single { it.video == videoId(2) }
        assertEquals(1000.seconds, second.position)
        assertTrue(second.isCompleted)
    }

    /** AC-10: RecordWatchHistory = false writes nothing and starts no watch session; a live subject writes nothing. */
    @Test
    fun ac10SettingOffAndLiveRecordNothing() = runTest {
        settings.set(AppSettings.RecordWatchHistory, false)
        val history = history(signedIn())
        history.startRecording(subject).apply {
            onProgress(30.seconds, true)
            finish(40.seconds)
        }
        runCurrent()
        assertTrue(local.writes.isEmpty())
        assertTrue(fake.calls.none { it.startsWith("startWatchSession") })

        settings.set(AppSettings.RecordWatchHistory, true)
        history.startRecording(subject.copy(isLive = true)).finish(40.seconds)
        runCurrent()
        assertTrue(local.writes.isEmpty())
        assertTrue(fake.calls.isEmpty())
    }

    /** AC-11: signed in → one watch session; calls forwarded in order. */
    @Test
    fun ac11AccountRecordingForwardsInOrder() = runTest {
        history(signedIn()).startRecording(subject).apply {
            onProgress(1.seconds, true)
            onSeek(1.seconds, 50.seconds)
            onProgress(51.seconds, true)
            finish(60.seconds)
        }
        runCurrent()
        assertEquals(listOf("startWatchSession($v)"), fake.calls)
        assertEquals(
            listOf(
                WatchReport.Progress(v, 1.seconds, true),
                WatchReport.Seek(v, 1.seconds, 50.seconds),
                WatchReport.Progress(v, 51.seconds, true),
                WatchReport.Finish(v, 60.seconds),
            ),
            fake.watchReports,
        )
        assertEquals(60.seconds, local.of(ownerA).single().position)
    }

    /** AC-11: a guest sends nothing to the account; a failing watch session keeps local recording working. */
    @Test
    fun ac11GuestAndFailingSession() = runTest {
        history(guest()).startRecording(subject).finish(60.seconds)
        runCurrent()
        assertTrue(fake.calls.isEmpty())
        assertTrue(fake.watchReports.isEmpty())

        fake.startWatchSessionResult = AppResult.Failure(AppError.Network("offline"))
        history(signedIn()).startRecording(subject).apply {
            onSeek(0.seconds, 70.seconds)
            finish(80.seconds)
        }
        runCurrent()
        assertEquals(listOf(70, 80).map { it.seconds }, localPositions(ownerA))
        assertTrue(fake.watchReports.isEmpty())
    }

    /** AC-12: after switchTo(B) or signOut(A) mid-recording nothing more is written, locally or to the account. */
    @Test
    fun ac12IdentityChangeStopsTheRecording() = runTest {
        listOf<suspend (TestAuthRepository) -> Unit>({ it.switchTo(accountB.id) }, { it.signOut(accountA.id) })
            .forEach { change ->
                local.writes.clear()
                val auth = signedIn()
                val recording = history(auth).startRecording(subject)
                recording.onProgress(1.seconds, true)
                runCurrent()
                val reports = fake.watchReports.size
                change(auth)
                recording.onSeek(1.seconds, 300.seconds)
                recording.finish(320.seconds)
                runCurrent()
                assertEquals(listOf(1.seconds), localPositions(ownerA))
                assertTrue(localPositions(ownerB).isEmpty())
                assertTrue(localPositions(HistoryOwner.Guest).isEmpty())
                assertEquals(reports, fake.watchReports.size)
            }
    }

    /** AC-12 / AC-13: a sign-out while the watch session starts leaves no row of A behind (not even the first). */
    @Test
    fun ac12SignOutDuringSessionStartWritesNothing() = runTest {
        val gate = CompletableDeferred<Unit>()
        youtube = object : AuthenticatedYouTube by fake {
            override suspend fun startWatchSession(video: VideoId): AppResult<WatchSession> {
                gate.await()
                return fake.startWatchSession(video)
            }
        }
        val auth = signedIn()
        val recording = history(auth).startRecording(subject)
        recording.onProgress(5.seconds, true)
        runCurrent()
        auth.signOut(accountA.id)
        runCurrent()
        gate.complete(Unit)
        recording.finish(30.seconds)
        runCurrent()
        assertTrue(local.writes.isEmpty(), "${local.writes.map { it.first }}")
        assertTrue(local.rows.value.isEmpty())
    }

    /** AC-13: signing A out removes A's rows and keeps the guest's and B's. */
    @Test
    fun ac13SignOutPurgesOnlyThatAccount() = runTest {
        seedRows()
        val auth = signedIn()
        history(auth)
        runCurrent()
        assertEquals(3, local.rows.value.size)
        auth.signOut(accountA.id)
        runCurrent()
        assertEquals(setOf(HistoryOwner.Guest, ownerB), local.rows.value.keys.map { it.first }.toSet())
    }

    /** AC-13a: no purge while Loading or with StorageUnavailable; after Loaded only unlisted accounts go. */
    @Test
    fun ac13aPurgeOnlyWhenLoaded() = runTest {
        seedRows()
        val loading = TestAuthRepository(loadState = AuthLoadState.Loading)
        history(loading)
        advanceTimeBy(24.hours)
        assertEquals(3, local.rows.value.size)

        history(TestAuthRepository(loadState = AuthLoadState.StorageUnavailable))
        advanceTimeBy(1.hours)
        assertEquals(3, local.rows.value.size)

        loading.finishLoading(AuthLoadState.Loaded, accounts = listOf(accountA))
        runCurrent()
        assertEquals(setOf(HistoryOwner.Guest, ownerA), local.rows.value.keys.map { it.first }.toSet())
    }

    /**
     * AC-13a (review regression): Loaded may reach the purge before the loaded accounts do (combine collects each
     * flow separately; AppScope is multi-threaded). The purge reads the current values and deletes nothing.
     */
    @Test
    fun ac13aLoadedBeforeAccountsReachTheCollectorPurgesNothing() = runTest {
        seedRows()
        val base = TestAuthRepository(loadState = AuthLoadState.Loading)
        DefaultPlaybackHistory(youtube, laggingAccounts(base), local, settings, FakeClock(), backgroundScope)
        advanceTimeBy(5.seconds)
        base.finishLoading(accounts = listOf(accountA, accountB), active = accountA)
        runCurrent() // Loaded is delivered now; the account list only after the lag.
        assertEquals(3, local.rows.value.size)
        advanceTimeBy(5.seconds)
        assertEquals(3, local.rows.value.size)

        base.signOut(accountB.id)
        advanceTimeBy(5.seconds)
        assertEquals(setOf(HistoryOwner.Guest, ownerA), local.rows.value.keys.map { it.first }.toSet())
    }

    /** AC-13b: resume waits for loading and resolves as the loaded identity, within the timeout. */
    @Test
    fun ac13bResumeWaitsForTheLoadedIdentity() = runTest {
        local.put(ownerA, localEntry(1, 125.seconds))
        val auth = TestAuthRepository(loadState = AuthLoadState.Loading)
        val history = history(auth)
        val resume = async { history.resumePosition(v, 600.seconds) }
        advanceTimeBy(1.seconds)
        auth.finishLoading(accounts = listOf(accountA), active = accountA)
        assertEquals(125.seconds, resume.await())

        val slow = history(TestAuthRepository(loadState = AuthLoadState.Loading))
        assertNull(slow.resumePosition(v, 600.seconds))
    }

    /** AC-13b: a recording started while Loading is attributed to the identity it loads as. */
    @Test
    fun ac13bRecordingStartedWhileLoading() = runTest {
        val auth = TestAuthRepository(loadState = AuthLoadState.Loading)
        val recording = history(auth).startRecording(subject)
        recording.onProgress(1.seconds, true)
        recording.onSeek(1.seconds, 90.seconds)
        runCurrent()
        assertTrue(local.writes.isEmpty())
        auth.finishLoading(accounts = listOf(accountA), active = accountA)
        recording.finish(100.seconds)
        runCurrent()
        assertEquals(listOf(1, 90, 100).map { it.seconds }, localPositions(ownerA))
        assertTrue(localPositions(HistoryOwner.Guest).isEmpty())
        assertEquals(
            listOf(
                WatchReport.Progress(v, 1.seconds, true),
                WatchReport.Seek(v, 1.seconds, 90.seconds),
                WatchReport.Finish(v, 100.seconds),
            ),
            fake.watchReports,
        )
    }

    /** AC-14: finish after the caller's scope is cancelled is still written; later calls are ignored. */
    @Test
    fun ac14FinishOutlivesTheCallerScope() = runTest {
        val history = history(guest())
        // The player's scope (viewModelScope) starts the recording and is cancelled before finish().
        val caller = CoroutineScope(Job() + StandardTestDispatcher(testScheduler))
        lateinit var recording: PlaybackRecording
        caller.launch { recording = history.startRecording(subject) }
        runCurrent()
        caller.cancel()
        recording.finish(200.seconds)
        recording.finish(300.seconds)
        recording.onProgress(400.seconds, true)
        recording.onSeek(400.seconds, 500.seconds)
        runCurrent()
        assertEquals(200.seconds, localPositions(HistoryOwner.Guest).last())
        assertTrue(localPositions(HistoryOwner.Guest).none { it > 200.seconds })
        assertEquals(200.seconds, local.of(HistoryOwner.Guest).single().position)
    }

    private suspend fun seedRows() {
        local.put(HistoryOwner.Guest, localEntry(1, 30.seconds))
        local.put(ownerA, localEntry(2, 30.seconds))
        local.put(ownerB, localEntry(3, 30.seconds))
    }
}
