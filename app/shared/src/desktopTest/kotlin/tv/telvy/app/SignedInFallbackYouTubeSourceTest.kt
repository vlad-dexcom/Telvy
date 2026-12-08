@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.model.StreamInfo
import tv.telvy.core.model.VideoCodec
import tv.telvy.core.model.VideoStream
import tv.telvy.core.testing.FakeClock
import tv.telvy.core.testing.Fixtures
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.data.youtube.api.AgeGatedPlayback
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.ContractFakes
import tv.telvy.data.youtube.testing.ContractScenario
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import tv.telvy.data.youtube.testing.FakeStreamDeobfuscator
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.data.youtube.testing.YouTubeSourceContract
import tv.telvy.data.youtube.testing.videoDetailsOf
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** signed-in-streams §3.6: AC-1, AC-2, AC-4, AC-5, AC-7, AC-12, AC-13. */
@Suppress("TooManyFunctions")
class SignedInFallbackYouTubeSourceTest {
    private val video = Fixtures.video.id
    private val clock = FakeClock(Instant.fromEpochSeconds(1_800_000_000))
    private val anonymous = FakeYouTubeSource().apply {
        videoDetailsResult = ageRestricted
        streamsResult = ageRestricted
    }
    private val youtube = FakeAuthenticatedYouTube()
    private val deobfuscator = FakeStreamDeobfuscator()
    private val auth = SwitchingAuth()
    private val resolved = mutableListOf<String>()
    private val previousSink = Log.sink
    private val previousLevel = Log.minLevel
    private val logs = RecordingLogSink().also {
        Log.sink = it
        Log.minLevel = LogLevel.Verbose
    }

    @AfterTest
    fun restoreLog() {
        Log.sink = previousSink
        Log.minLevel = previousLevel
    }

    private fun TestScope.source() = SignedInFallbackYouTubeSource(
        anonymous = anonymous,
        authenticated = { youtube.also { resolved += "authenticated" } },
        deobfuscator = { deobfuscator.also { resolved += "deobfuscator" } },
        auth = { auth.also { resolved += "auth" } },
        clock = clock,
        scope = backgroundScope,
    )

    private fun playback(accountId: String, url: String = "https://rr1.googlevideo.com/a") = AgeGatedPlayback(
        details = videoDetailsOf(Fixtures.video),
        streams = StreamInfo(
            video,
            listOf(VideoStream(url, VideoCodec.H264, 1920, 1080, 30, 1, false, "video/mp4")),
            emptyList(),
            emptyList(),
            null,
            null,
            expiresAt = clock.now() + 6.hours,
            requestHeaders = mapOf("User-Agent" to "tv"),
        ),
        accountId = accountId,
    )

    private fun succeedFor(account: () -> String?) {
        youtube.ageGatedPlaybackResult = { AppResult.Success(playback(checkNotNull(account()))) }
    }

    @Test
    fun ac1ConcurrentDetailsAndStreamsShareOneFallbackCall() = runTest {
        succeedFor { auth.activeAccount.value?.id }
        youtube.ageGatedPlaybackGate = CompletableDeferred()
        val source = source()
        val details = async { source.videoDetails(video) }
        val streams = async { source.streams(video) }
        runCurrent()
        youtube.ageGatedPlaybackGate?.complete(Unit)
        assertEquals(Fixtures.video.title, details.await().success().video.title)
        assertEquals("https://rr1.googlevideo.com/a", streams.await().success().video.single().url)
        assertEquals(1, youtube.ageGatedPlaybackCalls)
        // Cached until the streams expire.
        source.streams(video).success()
        source.videoDetails(video).success()
        assertEquals(1, youtube.ageGatedPlaybackCalls)
        clock.advanceBy(6.hours)
        source.streams(video).success()
        assertEquals(2, youtube.ageGatedPlaybackCalls)
    }

    /**
     * The player calls `streams` (also the refresh after resume) on the main thread. The authenticated `player` call
     * and the n/sig extractor (Rhino) start on the app scope, never on the caller's thread.
     */
    @Test
    fun fallbackWorkNeverRunsOnTheCallersThread() {
        succeedFor { auth.activeAccount.value?.id }
        val main = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "fake-main") }
        val app = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "fake-app") }
        val threads = java.util.Collections.synchronizedList(mutableListOf<String>())
        val appScope = CoroutineScope(SupervisorJob() + app.asCoroutineDispatcher())
        try {
            val source = SignedInFallbackYouTubeSource(
                anonymous = anonymous,
                authenticated = { youtube.also { threads += Thread.currentThread().name.substringBefore(" @") } },
                deobfuscator = { deobfuscator.also { threads += Thread.currentThread().name.substringBefore(" @") } },
                auth = { auth },
                clock = clock,
                scope = appScope,
            )
            kotlinx.coroutines.runBlocking(main.asCoroutineDispatcher()) {
                source.streams(video).success()
                source.streams(video, refresh = true).success()
            }
            assertEquals(listOf("fake-app", "fake-app", "fake-app", "fake-app"), threads.toList())
        } finally {
            appScope.cancel()
            main.shutdown()
            app.shutdown()
        }
    }

    /** A fallback whose callers were all cancelled is never handed out later (stale result or expired URLs). */
    @Test
    fun aCancelledFallbackIsNotReusedLater() = runTest {
        succeedFor { auth.activeAccount.value?.id }
        youtube.ageGatedPlaybackGate = CompletableDeferred()
        val source = source()
        val caller = launch { source.streams(video) }
        runCurrent()
        caller.cancel()
        youtube.ageGatedPlaybackGate?.complete(Unit)
        runCurrent()
        youtube.ageGatedPlaybackGate = null
        youtube.ageGatedPlaybackResult = {
            AppResult.Success(playback(AnnaAccount.id, "https://rr3.googlevideo.com/c"))
        }
        assertEquals("https://rr3.googlevideo.com/c", source.streams(video).success().video.single().url)
        assertEquals(2, youtube.ageGatedPlaybackCalls)
    }

    @Test
    fun ac2GuestGetsTheSignInTextAndNothingAuthenticated() = runTest {
        auth.activeAccount.value = null
        val source = source()
        listOf(source.videoDetails(video), source.streams(video)).forEach {
            assertEquals(
                AppError.Unavailable(UnavailableReason.AgeRestrictedSignedOut, "Sign in to confirm your age"),
                it.failure(),
            )
        }
        assertEquals(0, youtube.ageGatedPlaybackCalls)
        assertEquals(0, deobfuscator.totalCalls)
        assertFalse("authenticated" in resolved || "deobfuscator" in resolved)
    }

    @Test
    fun ac5FailuresPassThroughAndAreNeverNotFound() = runTest {
        val source = source()
        listOf(
            AppError.Network("player: network error (IOException)"),
            AppError.Unavailable(UnavailableReason.AgeVerificationRequired, "player: age verification required"),
            AppError.Unavailable(UnavailableReason.BotCheck, "player: bot check"),
            AppError.Unavailable(UnavailableReason.Unsupported, "player js 05692067: self-check"),
            AppError.Unavailable(UnavailableReason.Unsupported, "streams rejected: 403"),
        ).forEach { error ->
            youtube.ageGatedPlaybackResult = { AppResult.Failure(error) }
            assertEquals(error, source.streams(video).failure())
        }
        youtube.ageGatedPlaybackResult = {
            AppResult.Failure(AppError.Unavailable(UnavailableReason.NotFound, "player: HTTP 404"))
        }
        assertEquals(
            AppError.Unavailable(UnavailableReason.AgeRestricted, "player: HTTP 404"),
            source.videoDetails(video).failure(),
        )
    }

    @Test
    fun ac5RefreshReRunsOnlyTheFallback() = runTest {
        succeedFor { auth.activeAccount.value?.id }
        val source = source()
        source.streams(video).success()
        val anonymousCalls = anonymous.calls.size
        youtube.ageGatedPlaybackResult = {
            AppResult.Success(playback(AnnaAccount.id, "https://rr2.googlevideo.com/b"))
        }
        val refreshed = source.streams(video, refresh = true).success()
        assertEquals("https://rr2.googlevideo.com/b", refreshed.video.single().url)
        assertEquals(2, youtube.ageGatedPlaybackCalls)
        assertEquals(anonymousCalls, anonymous.calls.size)
    }

    @Test
    fun ac7CacheIsPerAccountAndDroppedOnSwitchAndSignOut() = runTest {
        succeedFor { auth.activeAccount.value?.id }
        val source = source()
        source.streams(video).success()
        assertEquals(1, youtube.ageGatedPlaybackCalls)
        auth.switchTo(BorisAccount.id)
        source.streams(video).success()
        assertEquals(2, youtube.ageGatedPlaybackCalls, "B never gets A's cached result")
        auth.switchToGuest()
        val guest = source.streams(video).failure() as AppError.Unavailable
        assertEquals(UnavailableReason.AgeRestrictedSignedOut, guest.reason)
        auth.switchTo(AnnaAccount.id)
        source.streams(video).success()
        assertEquals(3, youtube.ageGatedPlaybackCalls)
    }

    @Test
    fun ac7AResultForAnotherAccountIsDiscarded() = runTest {
        youtube.ageGatedPlaybackResult = { AppResult.Success(playback(BorisAccount.id)) }
        val error = source().streams(video).failure()
        assertEquals(UnavailableReason.AgeRestricted, (error as AppError.Unavailable).reason)
    }

    @Test
    fun ac12SignedInAgeRestrictedFailureNeverShowsTheGuestText() = runTest {
        youtube.ageGatedPlaybackResult = {
            AppResult.Failure(AppError.Unavailable(UnavailableReason.AgeRestricted, "player: not playable"))
        }
        val error = source().videoDetails(video).failure()
        assertEquals(AppError.Unavailable(UnavailableReason.AgeRestricted, "player: not playable"), error)
    }

    @Test
    fun ac13OtherResultsMakeNoAuthenticatedRequest() = runTest {
        val notFound = AppResult.Failure(AppError.Unavailable(UnavailableReason.NotFound, "gone"))
        anonymous.videoDetailsResult = notFound
        anonymous.streamsResult = AppResult.Failure(AppError.Unavailable(UnavailableReason.GeoRestricted, "geo"))
        val source = source()
        assertSame(notFound, source.videoDetails(video))
        assertIs<AppResult.Failure>(source.streams(video))
        assertEquals(0, youtube.ageGatedPlaybackCalls)
        assertEquals(emptyList(), resolved, "no auth, InnerTube or extractor resolved")
    }

    @Test
    fun ac4OneSafeLogLinePerFailure() = runTest {
        youtube.ageGatedPlaybackResult = {
            AppResult.Failure(AppError.Unavailable(UnavailableReason.Unsupported, "player js 05692067: solve"))
        }
        source().streams(video).failure()
        val lines = logs.entries.map { it.message }.filter { "Age-gated" in it }
        assertEquals(listOf("Age-gated fallback failed: Unavailable(Unsupported): player js 05692067: solve"), lines)
        assertTrue(logs.entries.none { "googlevideo" in it.message })
    }

    private companion object {
        val ageRestricted = AppResult.Failure(
            AppError.Unavailable(UnavailableReason.AgeRestricted, "Sign in to confirm your age"),
        )
    }
}

/** AC-13: the fallback over the contract fake passes the whole YouTubeSourceContract. */
class SignedInFallbackYouTubeSourceContractTest : YouTubeSourceContract() {
    override val scenario: ContractScenario = ContractFakes.scenario

    override fun createSource(): YouTubeSource = SignedInFallbackYouTubeSource(
        anonymous = ContractFakes.source(),
        authenticated = { error("not on the contract path") },
        deobfuscator = { error("not on the contract path") },
        auth = { error("not on the contract path") },
        clock = FakeClock(),
        scope = CoroutineScope(SupervisorJob()),
    )
}

private fun <T> AppResult<T>.success(): T = when (this) {
    is AppResult.Success -> value
    is AppResult.Failure -> throw AssertionError("expected success: $error")
}

private fun AppResult<*>.failure(): AppError = when (this) {
    is AppResult.Success -> throw AssertionError("expected failure")
    is AppResult.Failure -> error
}
